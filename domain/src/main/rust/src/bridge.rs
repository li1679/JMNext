//! JNI owns only request lifetime and memory transfer. Work never waits on the UI thread.
use crate::{engine, message, reader};
use anyhow::{anyhow, Result};
use futures_util::{
    future::{AbortHandle, Abortable},
    FutureExt,
};
use jni::{
    objects::{JByteArray, JIntArray, JObject, JString, JValue},
    sys::{jboolean, jbyteArray, jint, jintArray, jlong},
    JNIEnv,
};
use std::{
    collections::HashMap,
    panic::{catch_unwind, AssertUnwindSafe},
    ptr,
    sync::{LazyLock, Mutex},
};
use tokio::runtime::{Builder, Runtime};

static RUNTIME: LazyLock<std::io::Result<Runtime>> = LazyLock::new(|| {
    Builder::new_multi_thread()
        .worker_threads(2)
        .max_blocking_threads(4)
        .thread_name("jm-core")
        .enable_all()
        .build()
});
static JOBS: LazyLock<Mutex<HashMap<jlong, AbortHandle>>> = LazyLock::new(Default::default);

fn submit(env: &mut JNIEnv, id: jlong, request: JByteArray, reply: JObject) -> Result<()> {
    let runtime = RUNTIME
        .as_ref()
        .map_err(|e| anyhow!("启动 Rust 核心失败：{e}"))?;
    let input = env.convert_byte_array(&request)?;
    let vm = env.get_java_vm()?;
    let receiver = env.new_global_ref(reply)?;
    let (cancel, registration) = AbortHandle::new_pair();
    JOBS.lock()
        .unwrap_or_else(|e| e.into_inner())
        .insert(id, cancel);
    runtime.spawn(async move {
        let result = Abortable::new(
            AssertUnwindSafe(engine::execute(input)).catch_unwind(),
            registration,
        )
        .await;
        JOBS.lock().unwrap_or_else(|e| e.into_inner()).remove(&id);
        let Ok(result) = result else { return };
        let result = result.unwrap_or_else(|_| Err(anyhow!("数据处理失败")));
        let Ok(mut env) = vm.attach_current_thread_as_daemon() else {
            return;
        };
        let sent = env.with_local_frame(8, |env| -> jni::errors::Result<()> {
            let (data, error, code) = match result {
                Ok(bytes) => (
                    JObject::from(env.byte_array_from_slice(&bytes)?),
                    JObject::null(),
                    0,
                ),
                Err(e) => {
                    let (action, reason) = crate::failure::describe(&e);
                    (
                        JObject::null(),
                        JObject::from(env.new_string(reason)?),
                        action as jint,
                    )
                }
            };
            env.call_method(
                receiver.as_obj(),
                "finish",
                "([BLjava/lang/String;I)V",
                &[
                    JValue::Object(&data),
                    JValue::Object(&error),
                    JValue::Int(code),
                ],
            )?;
            Ok(())
        });
        if sent.is_err() {
            // A failed byte[] allocation must not strand a coroutine or poison the next callback.
            let _ = env.exception_clear();
            let _ = env.call_method(receiver.as_obj(), "failed", "()V", &[]);
            let _ = env.exception_clear();
        }
    });
    Ok(())
}

#[no_mangle]
pub extern "system" fn Java_com_par9uet_jm_data_repository_nativecore_NativeCore_submit(
    mut env: JNIEnv,
    _receiver: JObject,
    id: jlong,
    request: JByteArray,
    reply: JObject,
) {
    let result = catch_unwind(AssertUnwindSafe(|| submit(&mut env, id, request, reply)))
        .unwrap_or_else(|_| Err(anyhow!("无法创建请求")));
    if let Err(e) = result {
        let _ = env.throw_new("java/lang/IllegalStateException", message(e));
    }
}

#[no_mangle]
pub extern "system" fn Java_com_par9uet_jm_data_repository_nativecore_NativeCore_cancel(
    _env: JNIEnv,
    _receiver: JObject,
    id: jlong,
) {
    if let Some(handle) = JOBS.lock().unwrap_or_else(|e| e.into_inner()).remove(&id) {
        handle.abort();
    }
}

#[no_mangle]
pub extern "system" fn Java_com_par9uet_jm_data_repository_nativecore_NativeCore_nativePlan(
    mut env: JNIEnv,
    _receiver: JObject,
    request: JByteArray,
) -> jbyteArray {
    let result = catch_unwind(AssertUnwindSafe(|| -> Result<_> {
        let bytes = env.convert_byte_array(&request)?;
        let plan = reader::plan(&bytes)?;
        Ok(env
            .byte_array_from_slice(&serde_json::to_vec(&plan)?)?
            .into_raw())
    }))
    .unwrap_or_else(|_| Err(anyhow!("阅读调度失败")));
    result.unwrap_or_else(|err| {
        let _ = env.throw_new("java/lang/IllegalArgumentException", message(err));
        ptr::null_mut()
    })
}

#[no_mangle]
pub extern "system" fn Java_com_par9uet_jm_data_repository_nativecore_NativeCore_nativeWindow(
    mut env: JNIEnv,
    _receiver: JObject,
    viewer: jlong,
    chapter: jint,
    count: jint,
    first: jint,
    last: jint,
    forward: jboolean,
    moving: jboolean,
    prefetch: jint,
    parallel: jint,
    heap: jlong,
    peak: jlong,
    running: jint,
    pages: JIntArray,
) -> jintArray {
    let result = catch_unwind(AssertUnwindSafe(|| -> Result<_> {
        let len = env.get_array_length(&pages)? as usize;
        let mut inline = [0; 16];
        let mut overflow;
        let resident = if len <= inline.len() {
            &mut inline[..len]
        } else {
            overflow = vec![0; len];
            &mut overflow[..]
        };
        if !resident.is_empty() {
            env.get_int_array_region(&pages, 0, resident)?;
        }
        let plan = reader::Window {
            count,
            first,
            last,
            forward: forward != 0,
            moving: moving != 0,
            prefetch,
            parallel,
            heap: heap.try_into()?,
            peak: peak.try_into()?,
            running: running.try_into()?,
        }
        .plan(resident)?;
        reader::show(viewer, chapter.try_into()?, first as usize, last as usize);
        let output = env.new_int_array(plan.len().try_into()?)?;
        env.set_int_array_region(&output, 0, &plan)?;
        Ok(output.into_raw())
    }))
    .unwrap_or_else(|_| Err(anyhow!("阅读窗口计算失败")));
    result.unwrap_or_else(|err| {
        let _ = env.throw_new("java/lang/IllegalArgumentException", message(err));
        ptr::null_mut()
    })
}

#[no_mangle]
pub extern "system" fn Java_com_par9uet_jm_data_repository_nativecore_NativeCore_nativeCloseReader(
    _env: JNIEnv,
    _receiver: JObject,
    viewer: jlong,
) {
    reader::close(viewer);
}

#[no_mangle]
pub extern "system" fn Java_com_par9uet_jm_data_repository_nativecore_NativeCore_nativeCache(
    mut env: JNIEnv,
    _receiver: JObject,
    path: JString,
    token: jlong,
    temp: JString,
) -> jlong {
    let result = catch_unwind(AssertUnwindSafe(|| -> Result<jlong> {
        let path: String = env.get_string(&path)?.into();
        let temporary: Option<String> = if temp.is_null() {
            None
        } else {
            Some(env.get_string(&temp)?.into())
        };
        crate::cache::pages::access(std::path::Path::new(&path), token, temporary.as_deref())
    }))
    .unwrap_or_else(|_| Err(anyhow!("阅读缓存操作失败")));
    result.unwrap_or_else(|err| {
        let _ = env.throw_new("java/lang/IllegalStateException", message(err));
        0
    })
}

#[no_mangle]
pub extern "system" fn Java_com_par9uet_jm_data_repository_nativecore_NativeCore_nativeId(
    mut env: JNIEnv,
    _receiver: JObject,
    text: JString,
    manual: jboolean,
) -> jint {
    catch_unwind(AssertUnwindSafe(|| {
        let Ok(s) = env.get_string(&text) else {
            return 0;
        };
        let s: String = s.into();
        let id = if manual != 0 {
            jm_source::browse::extract_digits(&s)
        } else {
            jm_source::browse::extract_comic_id(&s)
        };
        id.and_then(|v| i32::try_from(v).ok()).unwrap_or(0)
    }))
    .unwrap_or(0)
}
