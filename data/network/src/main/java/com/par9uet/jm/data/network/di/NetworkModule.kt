 package com.par9uet.jm.data.network.di

 import com.par9uet.jm.core.common.AppInitTask
 import com.par9uet.jm.data.network.Retrofit
 import com.par9uet.jm.data.network.service.RemoteSettingService
 import org.koin.dsl.bind
 import org.koin.dsl.module

 /** 网络层：仅剩 RemoteSettingService 使用 Retrofit，漫画数据全走 JmApiClient。 */
 val networkModule = module {
     single { Retrofit(get()) } bind AppInitTask::class
     single<RemoteSettingService> { get<Retrofit>().createService(RemoteSettingService::class.java) }
 }
