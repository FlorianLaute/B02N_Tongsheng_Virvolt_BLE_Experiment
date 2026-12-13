package com.example.virvolt.utils

import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.example.virvolt.VirvoltApplication

class VirvoltViewModelFactory(
    private val application: VirvoltApplication,
    private val lifecycleOwner: LifecycleOwner
) : ViewModelProvider.Factory {

    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(VirvoltViewModel::class.java)) {
            return VirvoltViewModel(application, lifecycleOwner) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
    }
}
