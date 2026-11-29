package com.elisalas.wristload

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.elisalas.wristload.databinding.ItemAppBinding
import com.elisalas.wristload.databinding.ItemPhoneApkBinding
import java.io.File

/** Small in-memory cache so icons don't get re-decoded on every list update. */
object IconCache {
    private val cache = LruCache<String, Bitmap>(300)

    fun show(view: ImageView, file: File?) {
        val bmp = file?.let { f ->
            val key = f.path + f.lastModified()
            cache.get(key) ?: BitmapFactory.decodeFile(f.path)?.also { cache.put(key, it) }
        }
        if (bmp != null) view.setImageBitmap(bmp) else view.setImageResource(R.drawable.ic_app_placeholder)
    }
}

/** "com.example.my_cool_app" → "My Cool App" — used until the real name is loaded. */
fun prettyName(pkg: String): String {
    val skip = setOf("android", "app", "wear", "watch", "watchface", "mobile", "free", "pro", "com", "org")
    val last = pkg.split('.').lastOrNull { it.lowercase() !in skip } ?: pkg.substringAfterLast('.')
    return last.replace('_', ' ').replace('-', ' ')
        .replace(Regex("([a-z])([A-Z])"), "$1 $2")
        .split(' ').filter { it.isNotBlank() }
        .joinToString(" ") { it.replaceFirstChar(Char::uppercase) }
}

class WatchAppAdapter(
    private val onOpen: (WatchApp) -> Unit,
    private val onUninstall: (WatchApp) -> Unit,
) : ListAdapter<WatchApp, WatchAppAdapter.VH>(DIFF) {

    class VH(val b: ItemAppBinding) : RecyclerView.ViewHolder(b.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(ItemAppBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(h: VH, pos: Int) {
        val app = getItem(pos)
        h.b.label.text = app.label ?: prettyName(app.pkg)
        val ver = if (app.version.isNotEmpty()) " · v${app.version}" else ""
        h.b.pkg.text = app.pkg + ver + if (app.system) " · system" else ""
        IconCache.show(h.b.icon, app.icon)
        h.b.open.setOnClickListener { onOpen(app) }
        // Uninstalling system apps can break the watch, so we don't offer it.
        h.b.uninstall.visibility = if (app.system) View.GONE else View.VISIBLE
        h.b.uninstall.setOnClickListener { onUninstall(app) }
    }

    companion object {
        val DIFF = object : DiffUtil.ItemCallback<WatchApp>() {
            override fun areItemsTheSame(a: WatchApp, b: WatchApp) = a.pkg == b.pkg
            override fun areContentsTheSame(a: WatchApp, b: WatchApp) = a == b
        }
    }
}

class PhoneApkAdapter(
    private val onInstall: (PhoneApk) -> Unit,
) : ListAdapter<PhoneApkAdapter.Row, PhoneApkAdapter.VH>(DIFF) {

    /** [watchVersion] is the version code already on the watch, if any. */
    data class Row(val apk: PhoneApk, val watchVersion: Long?, val connected: Boolean)

    class VH(val b: ItemPhoneApkBinding) : RecyclerView.ViewHolder(b.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(ItemPhoneApkBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(h: VH, pos: Int) {
        val row = getItem(pos)
        val m = row.apk.meta
        val ctx = h.itemView.context
        h.b.label.text = m.label
        val mb = row.apk.file.length() / 1_048_576.0
        val size = if (mb >= 1) "%.1f MB".format(mb) else "%.0f KB".format(row.apk.file.length() / 1024.0)
        h.b.sub.text = "${m.versionName?.let { "v$it · " } ?: ""}$size · ${row.apk.file.name}"
        IconCache.show(h.b.icon, m.icon)

        val (state, color, button) = when {
            !m.isWatchApp -> Triple("Phone app — may not run on the watch", R.color.bad, "Install")
            row.watchVersion == null -> Triple(if (row.connected) "Not on watch" else "Watch app", R.color.off, "Install")
            row.watchVersion < m.versionCode -> Triple("Update available", R.color.busy, "Update")
            row.watchVersion == m.versionCode -> Triple("Installed ✓", R.color.ok, "Reinstall")
            else -> Triple("Watch has a newer version", R.color.off, "Install")
        }
        h.b.state.text = state
        h.b.state.setTextColor(ContextCompat.getColor(ctx, color))
        h.b.install.text = button
        h.b.install.isEnabled = row.connected
        h.b.install.setOnClickListener { onInstall(row.apk) }
    }

    companion object {
        val DIFF = object : DiffUtil.ItemCallback<Row>() {
            override fun areItemsTheSame(a: Row, b: Row) = a.apk.file.path == b.apk.file.path
            override fun areContentsTheSame(a: Row, b: Row) = a == b
        }
    }
}
