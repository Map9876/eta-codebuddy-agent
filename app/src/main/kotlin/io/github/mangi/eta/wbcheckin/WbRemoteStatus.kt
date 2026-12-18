package io.github.mangi.eta.wbcheckin

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject

/**
 * 远程控制连接状态（全局）。connected=true 表示已连上中继服务器。
 * 同时承载"远程发起的对话"标记、未读计数、回前台待提示队列（持久化，进程重启不丢）。
 */
internal object WbRemoteStatus {
    data class Status(val connected: Boolean = false, val host: String = "")

    private val _state = MutableStateFlow(Status())
    val state: StateFlow<Status> = _state

    fun connected(host: String) { _state.value = Status(true, host) }
    fun disconnected() { _state.value = Status() }

    // ---- 远程对话标记 / 未读 / 待提示（SharedPreferences 持久化） ----
    private const val GROUP = "eta_remote_conv"
    private const val KEY_REMOTE_IDS = "remote_ids"      // JSON 数组
    private const val KEY_UNREAD = "unread"              // JSON 对象 {id: count}
    private const val KEY_PENDING = "pending_notice"     // JSON 数组，回前台待提示的对话 id

    @Volatile private var prefs: SharedPreferences? = null

    /** App 是否在前台（由 AgentAppRoot 生命周期更新），用于决定是否延迟到回前台才提示远程对话。 */
    @Volatile var foreground: Boolean = false

    fun init(context: Context) {
        if (prefs == null) {
            synchronized(this) {
                if (prefs == null) prefs = context.applicationContext.getSharedPreferences(GROUP, Context.MODE_PRIVATE)
            }
        }
    }

    private fun remoteIds(): MutableSet<String> {
        val raw = prefs?.getString(KEY_REMOTE_IDS, "[]") ?: "[]"
        return runCatching {
            val arr = org.json.JSONArray(raw)
            (0 until arr.length()).mapTo(mutableSetOf()) { arr.optString(it) }
        }.getOrDefault(mutableSetOf())
    }

    private fun saveRemoteIds(ids: Set<String>) {
        val arr = org.json.JSONArray()
        ids.forEach { arr.put(it) }
        prefs?.edit()?.putString(KEY_REMOTE_IDS, arr.toString())?.apply()
    }

    fun isRemoteConversation(id: String): Boolean = id in remoteIds()

    /** 所有远程发起的对话 id（供列表投影徽章）。 */
    fun allRemoteConversationIds(): Set<String> = remoteIds()

    /** 所有未读计数（供列表投影徽章）。 */
    fun allUnreadCounts(): Map<String, Int> = unreadMap()

    fun markRemoteConversation(id: String) {
        val ids = remoteIds()
        if (ids.add(id)) saveRemoteIds(ids)
    }

    private fun unreadMap(): MutableMap<String, Int> {
        val raw = prefs?.getString(KEY_UNREAD, "{}") ?: "{}"
        return runCatching {
            val obj = JSONObject(raw)
            val map = mutableMapOf<String, Int>()
            obj.keys().forEach { map[it] = obj.optInt(it, 0) }
            map
        }.getOrDefault(mutableMapOf())
    }

    fun unreadCount(id: String): Int = unreadMap()[id] ?: 0

    fun bumpUnread(id: String) {
        val map = unreadMap()
        map[id] = (map[id] ?: 0) + 1
        saveUnread(map)
    }

    fun clearUnread(id: String) {
        val map = unreadMap()
        if (map.remove(id) != null) saveUnread(map)
    }

    private fun saveUnread(map: Map<String, Int>) {
        val obj = JSONObject()
        map.forEach { (k, v) -> obj.put(k, v) }
        prefs?.edit()?.putString(KEY_UNREAD, obj.toString())?.apply()
    }

    private fun pendingIds(): MutableList<String> {
        val raw = prefs?.getString(KEY_PENDING, "[]") ?: "[]"
        return runCatching {
            val arr = org.json.JSONArray(raw)
            (0 until arr.length()).mapTo(mutableListOf()) { arr.optString(it) }
        }.getOrDefault(mutableListOf())
    }

    private fun savePending(ids: List<String>) {
        val arr = org.json.JSONArray()
        ids.forEach { arr.put(it) }
        prefs?.edit()?.putString(KEY_PENDING, arr.toString())?.apply()
    }

    /** 远程新建对话且 App 在后台时加入待提示队列；回前台弹窗提示后消费。 */
    fun addPendingNotice(id: String) {
        val ids = pendingIds()
        if (id !in ids) { ids.add(id); savePending(ids) }
    }

    /** 取出并清空待提示队列（回前台消费一次）。 */
    fun consumePendingNotices(): List<String> {
        val ids = pendingIds()
        if (ids.isNotEmpty()) savePending(emptyList())
        return ids
    }
}
