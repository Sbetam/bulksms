package com.bulksms.app

import android.os.Handler
import android.os.Looper

/**
 * حالة الحملة الحالية. تُعدَّل دائمًا على الخيط الرئيسي،
 * والواجهة تسمع للتغييرات عن طريق [listener].
 */
object CampaignState {
    private val main = Handler(Looper.getMainLooper())

    var listener: (() -> Unit)? = null

    var running = false
    var total = 0
    var done = 0
    var sent = 0
    var failed = 0
    val lines = ArrayList<String>()

    /** تُستدعى من الخيط الرئيسي قبل تشغيل الخدمة. */
    fun begin(count: Int) {
        running = true
        total = count
        done = 0
        sent = 0
        failed = 0
        lines.clear()
    }

    /** تُستدعى من أي خيط؛ التنفيذ يتم على الخيط الرئيسي. */
    fun update(block: CampaignState.() -> Unit) {
        main.post {
            block(this)
            listener?.invoke()
        }
    }
}
