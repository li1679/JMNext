package com.par9uet.jm.data.repository.di

import com.par9uet.jm.data.repository.ComicRepository
import com.par9uet.jm.data.database.dao.DownloadComicDao
import com.par9uet.jm.data.repository.RemoteSettingRepository
import com.par9uet.jm.data.repository.UserRepository
import com.par9uet.jm.data.repository.impl.ComicRepositoryImpl
import com.par9uet.jm.data.repository.impl.RemoteSettingRepositoryImpl
import com.par9uet.jm.data.repository.impl.UpdateRepositoryImpl
import com.par9uet.jm.data.repository.UpdateRepository
import com.par9uet.jm.data.repository.impl.UserRepositoryImpl
import org.koin.dsl.bind
import org.koin.dsl.module

/** 漫画、账户和线路共用同一 Rust 核心，系统更新独立于漫画线路。 */
val repositoryModule = module {
    single { DownloadComicDao(get(), get()) }
    single { ComicRepositoryImpl(get()) } bind ComicRepository::class
    single { UserRepositoryImpl(get(), get()) } bind UserRepository::class
    single { RemoteSettingRepositoryImpl() } bind RemoteSettingRepository::class
    single { UpdateRepositoryImpl() } bind UpdateRepository::class
}
