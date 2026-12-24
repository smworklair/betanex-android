package com.smworklair.betanex.di

import androidx.room.Room
import com.smworklair.betanex.data.BaseUrlHolder
import com.smworklair.betanex.data.FinanceRepositoryImpl
import com.smworklair.betanex.data.InMemoryCookieJar
import com.smworklair.betanex.data.NexClientFactory
import com.smworklair.betanex.data.NexDatabase
import com.smworklair.betanex.data.TransferOutbox
import com.smworklair.betanex.domain.FinanceRepository
import com.smworklair.betanex.ui.FinanceViewModel
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module

val appModule = module {
    single { BaseUrlHolder("http://10.0.2.2:8080/") }
    single { InMemoryCookieJar() }
    single {
        val holder = get<BaseUrlHolder>()
        NexClientFactory.create(
            baseUrl = holder.get(),
            cookieJar = get<InMemoryCookieJar>(),
            baseUrlHolder = holder
        )
    }
    single {
        Room.databaseBuilder(androidContext(), NexDatabase::class.java, "betanex.db")
            .fallbackToDestructiveMigration(dropAllTables = true)
            .build()
    }
    single { get<NexDatabase>().accountDao() }
    single { get<NexDatabase>().outboxDao() }
    single<FinanceRepository> {
        FinanceRepositoryImpl(api = get(), accountDao = get(), cookieJar = get())
    }
    single { TransferOutbox(api = get(), outboxDao = get()) }
    viewModel { FinanceViewModel(repository = get(), outbox = get(), baseUrlHolder = get()) }
}
