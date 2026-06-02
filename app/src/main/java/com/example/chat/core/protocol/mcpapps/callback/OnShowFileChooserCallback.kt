package com.example.chat.core.protocol.mcpapps.callback

import android.net.Uri
import android.webkit.ValueCallback


/**
 * 文件选择器回调接口
 * 用于处理 WebView 中的 <input type="file"> 点击事件
**/
interface OnShowFileChooserCallback {
    fun onShowFileChooser(
        filePathCallback: ValueCallback<Array<Uri>>?,
        acceptTypes: Array<out String>,
        captureMode: String?
    ): Boolean
}
