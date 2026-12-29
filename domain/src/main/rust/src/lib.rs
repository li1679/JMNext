mod backup;
mod bridge;
mod cache;
mod downloads;
mod engine;
mod library;
mod media;
mod model;
mod offline;
mod reader;
mod search;
mod store;
mod update;
use std::ptr;

mod failure;

fn message(error: anyhow::Error) -> String {
    failure::describe(&error).1
}

struct Rows {
    row_bytes: usize,
    height: usize,
    stride: usize,
    span: usize,
}

impl Rows {
    fn new(width: usize, height: usize, stride: usize) -> Option<Self> {
        // Canvas maps integer rectangles through floats. Keep pixel centers exactly representable.
        const MAX_DIMENSION: usize = 1 << 23;
        if width == 0 || height == 0 || width > MAX_DIMENSION || height > MAX_DIMENSION {
            return None;
        }
        let row_bytes = width.checked_mul(4)?;
        if stride < row_bytes || stride % 4 != 0 {
            return None;
        }
        let span = (height - 1).checked_mul(stride)?.checked_add(row_bytes)?;
        if span > isize::MAX as usize {
            return None;
        }
        Some(Self {
            row_bytes,
            height,
            stride,
            span,
        })
    }
}

unsafe fn copy_pixels<const OPAQUE: bool>(source: *const u8, destination: *mut u8, bytes: usize) {
    ptr::copy_nonoverlapping(source, destination, bytes);
    if OPAQUE {
        // AndroidBitmap RGBA_8888 stores alpha at byte 3. Opaque inputs may have arbitrary
        // bytes there. Premultiplied outputs need full alpha for those pixels.
        for alpha in (3..bytes).step_by(4) {
            destination.add(alpha).write(255);
        }
    }
}

// Both pointers must cover their respective row spans and remain locked during the copy.
unsafe fn copy_strips<const OPAQUE: bool>(
    source: *const u8,
    src: &Rows,
    destination: *mut u8,
    dst: &Rows,
    seed: usize,
) -> Option<()> {
    if source.is_null()
        || destination.is_null()
        || seed == 0
        || src.row_bytes != dst.row_bytes
        || src.height != dst.height
    {
        return None;
    }
    let src_start = source as usize;
    let dst_start = destination as usize;
    let src_end = src_start.checked_add(src.span)?;
    let dst_end = dst_start.checked_add(dst.span)?;
    if src_start < dst_end && dst_start < src_end {
        return None;
    }

    let strip_height = src.height / seed;
    let mut rows = strip_height + src.height % seed;
    let mut source_row = src.height;
    let mut destination_row = 0;
    let packed = src.stride == src.row_bytes && dst.stride == dst.row_bytes;

    // Work upward through the source, but keep the row order within each strip.
    // When seed exceeds the image height, the first strip already covers the entire image.
    loop {
        source_row -= rows;
        if packed {
            copy_pixels::<OPAQUE>(
                source.add(source_row * src.stride),
                destination.add(destination_row * dst.stride),
                rows * src.row_bytes,
            );
        } else {
            for row in 0..rows {
                copy_pixels::<OPAQUE>(
                    source.add((source_row + row) * src.stride),
                    destination.add((destination_row + row) * dst.stride),
                    src.row_bytes,
                );
            }
        }
        if source_row == 0 {
            return Some(());
        }
        destination_row += rows;
        rows = strip_height;
    }
}

// Only a private, tightly packed software bitmap can be permuted in place.
// A B C D [tail] -> D C B A [tail] -> D [tail] C B A. Reserve the
// remainder before changing any pixel so a declined operation is a no-op.
fn restore_packed(pixels: &mut [u8], rows: &Rows, seed: usize) -> Option<()> {
    if rows.stride != rows.row_bytes
        || pixels.len() != rows.span
        || !(2..=rows.height).contains(&seed)
    {
        return None;
    }
    let block = rows.height / seed * rows.row_bytes;
    let end = block * seed;
    let mut tail = Vec::new();
    tail.try_reserve_exact(pixels.len() - end).ok()?;
    tail.extend_from_slice(&pixels[end..]);
    let (left, right) = pixels[..end].split_at_mut(seed / 2 * block);
    for (a, b) in left
        .chunks_exact_mut(block)
        .zip(right.rchunks_exact_mut(block))
    {
        a.swap_with_slice(b);
    }
    if !tail.is_empty() {
        pixels.copy_within(block..end, block + tail.len());
        pixels[block..block + tail.len()].copy_from_slice(&tail);
    }
    Some(())
}

#[cfg(target_os = "android")]
mod android {
    use super::{copy_strips, restore_packed, Rows};
    use std::ffi::c_void;
    use std::mem::ManuallyDrop;
    use std::ptr;

    // Opaque JNIEnv* and jobject values are forwarded unchanged to the NDK.
    type Env = *mut c_void;
    type Object = *mut c_void;

    const BITMAP_SUCCESS: i32 = 0;
    const BITMAP_FORMAT_RGBA_8888: i32 = 1;

    #[repr(C)]
    #[derive(Default)]
    struct BitmapInfo {
        width: u32,
        height: u32,
        stride: u32,
        format: i32,
        flags: u32,
    }

    #[link(name = "jnigraphics")]
    extern "C" {
        fn AndroidBitmap_getInfo(env: Env, bitmap: Object, info: *mut BitmapInfo) -> i32;
        fn AndroidBitmap_lockPixels(env: Env, bitmap: Object, pixels: *mut *mut c_void) -> i32;
        fn AndroidBitmap_unlockPixels(env: Env, bitmap: Object) -> i32;
    }

    fn bitmap_rows(env: Env, bitmap: Object) -> Option<Rows> {
        let mut info = BitmapInfo::default();
        if unsafe { AndroidBitmap_getInfo(env, bitmap, &mut info) } != BITMAP_SUCCESS
            || info.format != BITMAP_FORMAT_RGBA_8888
        {
            return None;
        }
        Rows::new(
            info.width as usize,
            info.height as usize,
            info.stride as usize,
        )
    }

    struct LockedPixels {
        env: Env,
        bitmap: Object,
        pixels: *mut u8,
    }

    impl LockedPixels {
        fn lock(env: Env, bitmap: Object) -> Option<Self> {
            let mut pixels = ptr::null_mut();
            if unsafe { AndroidBitmap_lockPixels(env, bitmap, &mut pixels) } != BITMAP_SUCCESS {
                return None;
            }
            // Even a successful lock with a null pixel pointer must be paired with an unlock.
            Some(Self {
                env,
                bitmap,
                pixels: pixels.cast(),
            })
        }

        fn unlock_pixels(&self) -> bool {
            unsafe { AndroidBitmap_unlockPixels(self.env, self.bitmap) == BITMAP_SUCCESS }
        }

        fn unlock(self) -> bool {
            ManuallyDrop::new(self).unlock_pixels()
        }
    }

    impl Drop for LockedPixels {
        fn drop(&mut self) {
            self.unlock_pixels();
        }
    }

    #[no_mangle]
    pub extern "system" fn Java_com_par9uet_jm_domain_image_NativeStrips_nativeRestore(
        env: Env,
        _receiver: Object,
        bitmap: Object,
        seed: i32,
    ) -> i32 {
        if bitmap.is_null() || seed <= 1 {
            return 0;
        }
        let Some(rows) = bitmap_rows(env, bitmap) else {
            return 0;
        };
        if rows.stride != rows.row_bytes {
            return 0;
        }
        let Some(lock) = LockedPixels::lock(env, bitmap) else {
            return 0;
        };
        // Kotlin supplies an unpublished, fully decoded mutable ARGB_8888
        // bitmap. No row padding is exposed and the slice ends before unlock.
        let restored = !lock.pixels.is_null()
            && restore_packed(
                unsafe { std::slice::from_raw_parts_mut(lock.pixels, rows.span) },
                &rows,
                seed as usize,
            )
            .is_some();
        if !lock.unlock() {
            -1
        } else {
            i32::from(restored)
        }
    }

    fn copy_bitmaps(
        env: Env,
        source: Object,
        destination: Object,
        seed: i32,
        source_opaque: bool,
    ) -> Option<bool> {
        if source.is_null() || destination.is_null() || seed <= 0 {
            return None;
        }
        let src = bitmap_rows(env, source)?;
        let dst = bitmap_rows(env, destination)?;
        let source = LockedPixels::lock(env, source)?;
        let destination = LockedPixels::lock(env, destination)?;
        unsafe {
            if source_opaque {
                copy_strips::<true>(source.pixels, &src, destination.pixels, &dst, seed as usize)
            } else {
                copy_strips::<false>(source.pixels, &src, destination.pixels, &dst, seed as usize)
            }
        }?;
        let destination_unlocked = destination.unlock();
        let source_unlocked = source.unlock();
        Some(destination_unlocked && source_unlocked)
    }

    #[no_mangle]
    pub extern "system" fn Java_com_par9uet_jm_domain_image_NativeStrips_nativeCopy(
        env: Env,
        _receiver: Object,
        source: Object,
        destination: Object,
        seed: i32,
        source_opaque: u8,
    ) -> i32 {
        match copy_bitmaps(env, source, destination, seed, source_opaque != 0) {
            None => 0,
            Some(true) => 1,
            Some(false) => -1,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::{copy_strips, restore_packed, Rows};

    #[test]
    fn in_place_matches_copy_including_uneven_last_strip() {
        for height in 2..=65 {
            let rows = Rows::new(3, height, 12).unwrap();
            let src: Vec<_> = (0..rows.span).map(|i| i as u8).collect();
            let mut dst = vec![0; rows.span];
            for seed in 2..=height {
                let mut packed = src.clone();
                unsafe { copy_strips::<false>(src.as_ptr(), &rows, dst.as_mut_ptr(), &rows, seed) }
                    .unwrap();
                restore_packed(&mut packed, &rows, seed).unwrap();
                assert_eq!(packed, dst, "height={height} seed={seed}");
            }
        }
    }

    fn assert_rows<const OPAQUE: bool>(
        reference: &[u8],
        seed: usize,
        src_stride: usize,
        dst_stride: usize,
    ) {
        let height = reference.len();
        let src = Rows::new(2, height, src_stride).unwrap();
        let dst = Rows::new(2, height, dst_stride).unwrap();
        let mut source = vec![0xab; src.stride * height];
        let mut destination = vec![0xcd; dst.stride * height];
        let mut expected = destination.clone();
        for (y, &expected_source_row) in reference.iter().enumerate() {
            for x in 0..src.row_bytes {
                source[y * src.stride + x] = (y * src.row_bytes + x) as u8;
                expected[y * dst.stride + x] = if OPAQUE && x % 4 == 3 {
                    255
                } else {
                    expected_source_row * src.row_bytes as u8 + x as u8
                };
            }
        }
        let original = source.clone();
        let result = unsafe {
            copy_strips::<OPAQUE>(source.as_ptr(), &src, destination.as_mut_ptr(), &dst, seed)
        };
        assert_eq!(result, Some(()));
        assert_eq!(destination, expected);
        assert_eq!(source, original);
    }

    #[test]
    fn reverses_strips_and_keeps_the_remainder_in_the_first_output_strip() {
        assert_rows::<false>(&[4, 5, 6, 7, 2, 3, 0, 1], 3, 8, 8);
        assert_rows::<false>(&[4, 5, 2, 3, 0, 1], 3, 8, 8);
    }

    #[test]
    fn copies_only_pixels_with_different_row_padding() {
        assert_rows::<false>(&[4, 5, 6, 7, 2, 3, 0, 1], 3, 12, 16);
    }

    #[test]
    fn handles_single_row_and_seed_greater_than_height() {
        assert_rows::<false>(&[0], 1, 8, 8);
        assert_rows::<false>(&[0, 1], 20, 12, 8);
        assert_rows::<false>(&[1, 0], 2, 8, 12);
    }

    #[test]
    fn opaque_copy_sets_alpha_and_preserves_rgb_and_padding() {
        assert_rows::<true>(&[1, 2, 0], 2, 8, 8);
        assert_rows::<true>(&[1, 2, 0], 2, 12, 16);
    }
}
