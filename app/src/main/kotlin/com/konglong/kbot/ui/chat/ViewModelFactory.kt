package com.konglong.kbot.ui.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider

/** 手写依赖注入下，给 ViewModel 传构造参数用的小工厂。 */
@Suppress("UNCHECKED_CAST")
fun <T : ViewModel> viewModelFactoryOf(create: () -> T): ViewModelProvider.Factory =
    object : ViewModelProvider.Factory {
        override fun <V : ViewModel> create(modelClass: Class<V>): V = create() as V
    }
