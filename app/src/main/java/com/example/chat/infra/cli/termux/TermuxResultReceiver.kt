package com.example.chat.infra.cli.termux

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log

/**
 * 接收 Termux RunCommandService 通过 PendingIntent 回传的执行结果。
 *
 * Termux 在命令结束后，会向我们注册的 PendingIntent 发起 broadcast，
 * 携带 stdout / stderr / exitCode 等数据。我们用 [TermuxExecutor.dispatchResult]
 * 把结果挂回原始 suspend 调用者。
 *
 * 必须在 AndroidManifest 中静态注册：
 * <receiver android:name=".infra.cli.termux.TermuxResultReceiver"
 *           android:exported="false"/>
 */
class TermuxResultReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val requestId = intent.getStringExtra(EXTRA_REQUEST_ID)
        if (requestId.isNullOrEmpty()) {
            Log.w(TAG, "收到 Termux 回调但缺少 requestId，丢弃")
            return
        }

        // Termux 把结果统一塞在 RESULT_BUNDLE 这个 Bundle 里
        val bundle: Bundle? = intent.getBundleExtra(BUNDLE_KEY)
        if (bundle == null) {
            Log.w(TAG, "Termux 回调 bundle 为 null, requestId=$requestId")
            TermuxExecutor.dispatchResult(
                requestId,
                TermuxExecutor.RawResult(
                    stdout = "",
                    stderr = "",
                    exitCode = -1,
                    errmsg = "Termux 未返回结果 bundle",
                )
            )
            return
        }

        val result = TermuxExecutor.RawResult(
            stdout = bundle.getString(KEY_STDOUT).orEmpty(),
            stderr = bundle.getString(KEY_STDERR).orEmpty(),
            exitCode = if (bundle.containsKey(KEY_EXIT_CODE)) bundle.getInt(KEY_EXIT_CODE) else -1,
            errmsg = bundle.getString(KEY_ERRMSG),
        )
        TermuxExecutor.dispatchResult(requestId, result)
    }

    companion object {
        private const val TAG = "TermuxResultReceiver"

        /** 我们自己附带在 Intent 上的 extra，用于关联请求与回调 */
        const val EXTRA_REQUEST_ID = "com.example.chat.termux.REQUEST_ID"

        /** Termux 在 RunCommandService 回调里使用的 Bundle key（与 Termux 协议一致） */
        const val BUNDLE_KEY = "result"
        private const val KEY_STDOUT = "stdout"
        private const val KEY_STDERR = "stderr"
        private const val KEY_EXIT_CODE = "exitCode"
        private const val KEY_ERRMSG = "errmsg"
    }
}
