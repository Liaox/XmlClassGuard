package com.xml.guard.utils

interface Disposable {
    fun dispose()
}

object NoOpDisposer {
    fun dispose(disposable: Disposable?) {
        disposable?.dispose()
    }
}