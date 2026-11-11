package com.directvc.call

/** Correlates service acknowledgements; cancellation releases the consent/capture closure. */
class ShareServiceRequests {
    private var request: ShareRequest? = null
    private var result: ((Boolean) -> Unit)? = null

    fun register(request: ShareRequest, result: (Boolean) -> Unit) {
        this.request = request
        this.result = result
    }
    fun current(request: ShareRequest) = this.request == request
    fun complete(request: ShareRequest, success: Boolean) {
        if (!current(request)) return
        val callback = result
        result = null
        callback?.invoke(success)
    }
    fun cancel(request: ShareRequest) {
        if (!current(request)) return
        this.request = null
        result = null
    }
}
