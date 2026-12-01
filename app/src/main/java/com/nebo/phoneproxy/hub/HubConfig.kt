package com.nebo.phoneproxy.hub

import android.content.Context
import java.util.UUID

/**
 * “已加入服务器”的本机身份（多手机节点模式，见 docs/HUB-API.md）。
 * 与 AppConfig 分开存：退出服务器时只清这里，AppConfig 里的隧道参数一并清空由 HubClient 负责。
 */
data class HubConfig(
    val hubUrl: String,
    val deviceId: String,
    val deviceKey: String,
    val slug: String,
    val name: String,
    val proxyName: String,
    /** 服务器下发：隧道是否多路复用（false = 每个请求单独一条工作连接）。必须与服务器 frps 一致。 */
    val tcpMux: Boolean = true,
    /** 服务器下发：预建工作连接数（tcpMux=false 时生效）。 */
    val poolCount: Int = 8,
) {
    /** 管理后台的主机名，用于界面展示。 */
    val hubHost: String get() = hubUrl.removePrefix("https://").removePrefix("http://").substringBefore('/')

    companion object {
        private const val PREFS = "hub"
        private const val K_URL = "hub_url"
        private const val K_ID = "device_id"
        private const val K_KEY = "device_key"
        private const val K_SLUG = "slug"
        private const val K_NAME = "name"
        private const val K_PROXY = "proxy_name"
        private const val K_INSTALL = "install_id"
        private const val K_ENABLED = "enabled"
        private const val K_REMOVED = "removed"
        private const val K_GATEWAY = "gateway"
        private const val K_TCP_MUX = "tcp_mux"
        private const val K_POOL = "pool_count"
        private const val K_NODE = "node_name"

        private fun p(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        fun load(ctx: Context): HubConfig? {
            val p = p(ctx)
            val url = p.getString(K_URL, null) ?: return null
            val id = p.getString(K_ID, null) ?: return null
            return HubConfig(
                hubUrl = url,
                deviceId = id,
                deviceKey = p.getString(K_KEY, "") ?: "",
                slug = p.getString(K_SLUG, "") ?: "",
                name = p.getString(K_NAME, "") ?: "",
                proxyName = p.getString(K_PROXY, "") ?: "",
                tcpMux = p.getBoolean(K_TCP_MUX, true),
                poolCount = p.getInt(K_POOL, 8),
            )
        }

        fun save(ctx: Context, c: HubConfig) {
            p(ctx).edit()
                .putString(K_URL, c.hubUrl).putString(K_ID, c.deviceId).putString(K_KEY, c.deviceKey)
                .putString(K_SLUG, c.slug).putString(K_NAME, c.name).putString(K_PROXY, c.proxyName)
                .putBoolean(K_TCP_MUX, c.tcpMux)
                .putInt(K_POOL, c.poolCount)
                .putBoolean(K_ENABLED, true).putBoolean(K_REMOVED, false)
                .apply()
        }

        /** 心跳回来的名称/代号可能被管理员改过：只更新这两项。 */
        fun updateNames(ctx: Context, slug: String, name: String) {
            p(ctx).edit().putString(K_SLUG, slug).putString(K_NAME, name).apply()
        }

        fun clear(ctx: Context, removedByAdmin: Boolean) {
            val install = installId(ctx)
            p(ctx).edit().clear().putString(K_INSTALL, install).putBoolean(K_REMOVED, removedByAdmin).apply()
        }

        /** 安装级随机 ID：同一安装重复扫码加入，服务器认作同一台设备（代号、端口不变）。 */
        fun installId(ctx: Context): String {
            val p = p(ctx)
            p.getString(K_INSTALL, null)?.let { return it }
            val id = UUID.randomUUID().toString()
            p.edit().putString(K_INSTALL, id).apply()
            return id
        }

        fun setTcpMux(ctx: Context, on: Boolean) = p(ctx).edit().putBoolean(K_TCP_MUX, on).apply()
        fun setPoolCount(ctx: Context, n: Int) = p(ctx).edit().putInt(K_POOL, n).apply()

        /** 本机所在节点的显示名（如“新加坡”），服务器下发。 */
        fun nodeName(ctx: Context): String? = p(ctx).getString(K_NODE, null)
        fun setNodeName(ctx: Context, name: String) = p(ctx).edit().putString(K_NODE, name).apply()

        fun isEnabled(ctx: Context) = p(ctx).getBoolean(K_ENABLED, true)
        fun setEnabled(ctx: Context, on: Boolean) = p(ctx).edit().putBoolean(K_ENABLED, on).apply()
        fun wasRemoved(ctx: Context) = p(ctx).getBoolean(K_REMOVED, false)

        /** 统一入口地址（网关），默认与 frps 同一台服务器的 21080。 */
        fun gateway(ctx: Context): String? = p(ctx).getString(K_GATEWAY, null)
        fun setGateway(ctx: Context, hostPort: String) = p(ctx).edit().putString(K_GATEWAY, hostPort).apply()
    }
}
