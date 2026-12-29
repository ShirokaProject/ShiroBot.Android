package org.shiroka.bot

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.shape.ShapeAppearanceModel
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import org.shiroka.bot.databinding.ViewFileManagerBinding
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

internal class FileManagerController(
    private val activity: Activity,
    private val binding: ViewFileManagerBinding,
    private val onClose: () -> Unit,
    private val onRequestUpload: () -> Unit,
    private val onRequestExport: (fileName: String, mimeType: String) -> Unit
) {
    private val sandboxRoot = File(activity.filesDir, "v1")
    private val appRoot = File(sandboxRoot, "app")
    private var currentDir: File = if (appRoot.exists()) appRoot else sandboxRoot
    private var pendingExportFile: File? = null

    private var editingFile: File? = null
    private var editorDirty = false
    private var bindingEditor = false

    private val dateFormat = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())

    private fun dp(n: Int): Int = (activity.resources.displayMetrics.density * n).roundToInt()

    private fun toast(msg: String) {
        Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
    }

    init {
        binding.fmToolbar.setNavigationOnClickListener {
            if (!navigateUp()) onClose()
        }
        binding.btnFmUp.setOnClickListener { navigateUp() }
        binding.btnFmUpload.setOnClickListener { onRequestUpload() }
        binding.btnFmCreate.setOnClickListener { showCreateDialog() }
        binding.btnFmRefresh.setOnClickListener { reload() }
        binding.btnFmApp.setOnClickListener { jumpTo(appRoot) }
        binding.btnFmPlugins.setOnClickListener { jumpTo(File(appRoot, "plugins")) }
        binding.btnFmAdapters.setOnClickListener { jumpTo(File(appRoot, "adapters")) }
        binding.btnFmLogs.setOnClickListener { jumpTo(File(appRoot, "logs")) }
        binding.btnFmV1.setOnClickListener { jumpTo(sandboxRoot) }

        binding.btnEditorClose.setOnClickListener { closeEditorWithGuard() }
        binding.btnEditorCopy.setOnClickListener {
            val cm = activity.getSystemService(ClipboardManager::class.java)
            cm?.setPrimaryClip(ClipData.newPlainText(binding.tvEditorTitle.text, binding.etEditorInput.text.toString()))
            toast("已复制全文")
        }
        binding.btnEditorSave.setOnClickListener { saveEditor() }

        binding.etEditorInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (!bindingEditor) {
                    editorDirty = true
                    updateEditorMeta()
                }
            }
        })
    }

    fun open() {
        if (!sandboxRoot.exists()) sandboxRoot.mkdirs()
        if (!appRoot.exists()) appRoot.mkdirs()
        if (!currentDir.exists() || !isInsideSandbox(currentDir)) {
            currentDir = appRoot
        }
        binding.fmEditorPage.visibility = View.GONE
        binding.fmBrowserPage.visibility = View.VISIBLE
        reload()
    }

    fun handleBack(): Boolean {
        if (binding.fmEditorPage.visibility == View.VISIBLE) {
            closeEditorWithGuard()
            return true
        }
        return navigateUp()
    }

    private fun isInsideSandbox(target: File): Boolean {
        val rootPath = sandboxRoot.canonicalPath
        val targetPath = target.canonicalPath
        return targetPath == rootPath || targetPath.startsWith(rootPath + File.separator)
    }

    private fun jumpTo(dir: File) {
        if (!dir.exists()) dir.mkdirs()
        if (isInsideSandbox(dir) && dir.isDirectory) {
            currentDir = dir
            reload()
        } else {
            toast("目录不可访问")
        }
    }

    private fun navigateUp(): Boolean {
        val parent = currentDir.parentFile ?: return false
        if (currentDir.canonicalPath == sandboxRoot.canonicalPath) return false
        if (!isInsideSandbox(parent)) return false
        currentDir = parent
        reload()
        return true
    }

    fun reload() {
        val rootPath = sandboxRoot.canonicalPath
        val curPath = currentDir.canonicalPath
        val rel = if (curPath == rootPath) "/v1" else "/v1" + curPath.removePrefix(rootPath)

        val entries = currentDir.listFiles()?.sortedWith(
            compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase(Locale.getDefault()) }
        ) ?: emptyList()

        binding.fmToolbar.subtitle = "$rel · ${entries.size} 项"
        binding.fmListContainer.removeAllViews()

        if (entries.isEmpty()) {
            val emptyCard = MaterialCardView(activity).apply {
                cardElevation = 0f
                strokeWidth = 0
                setCardBackgroundColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurfaceContainerHigh))
                shapeAppearanceModel = ShapeAppearanceModel.builder(
                    activity, 0, com.google.android.material.R.style.ShapeAppearance_Material3_ListItem_Single
                ).build()
            }
            val empty = TextView(activity).apply {
                text = "当前目录为空\n可点击上方「上传」或「新建」"
                textSize = 14f
                setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant))
                gravity = Gravity.CENTER
                setPadding(dp(20), dp(42), dp(20), dp(42))
            }
            emptyCard.addView(empty, ViewGroup.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT))
            binding.fmListContainer.addView(emptyCard, LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT))
            return
        }

        val surfaceHigh = MaterialColors.getColor(binding.fmListContainer, com.google.android.material.R.attr.colorSurfaceContainerHigh)
        val borderlessRipple = TypedValue().also {
            activity.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, it, true)
        }.resourceId

        entries.forEachIndexed { index, file ->
            val shapeOverlay = when {
                entries.size == 1 -> com.google.android.material.R.style.ShapeAppearance_Material3_ListItem_Single
                index == 0 -> com.google.android.material.R.style.ShapeAppearance_Material3_ListItem_First
                index == entries.lastIndex -> com.google.android.material.R.style.ShapeAppearance_Material3_ListItem_Last
                else -> com.google.android.material.R.style.ShapeAppearance_Material3_ListItem_Middle
            }
            val card = MaterialCardView(activity).apply {
                cardElevation = 0f
                strokeWidth = 0
                preventCornerOverlap = false
                setCardBackgroundColor(surfaceHigh)
                shapeAppearanceModel = ShapeAppearanceModel.builder(activity, 0, shapeOverlay).build()
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    if (file.isDirectory) {
                        currentDir = file
                        reload()
                    } else {
                        openFileSmart(file)
                    }
                }
                setOnLongClickListener {
                    showItemMenu(file)
                    true
                }
            }
            card.addView(buildFileRow(file, borderlessRipple), ViewGroup.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT))
            val lp = LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT)
            if (index < entries.lastIndex) lp.bottomMargin = dp(2)
            binding.fmListContainer.addView(card, lp)
        }

        binding.fmListScroll.post { binding.fmListScroll.scrollTo(0, 0) }
    }

    private fun buildFileRow(file: File, borderlessRipple: Int): LinearLayout {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(12), dp(8), dp(12))
        }

        val iconBg = MaterialCardView(activity).apply {
            radius = dp(14).toFloat()
            cardElevation = 0f
            strokeWidth = 0
            setCardBackgroundColor(
                MaterialColors.getColor(
                    this,
                    if (file.isDirectory) com.google.android.material.R.attr.colorPrimaryContainer
                    else com.google.android.material.R.attr.colorSurfaceContainerHighest
                )
            )
        }
        val iconView = ImageView(activity).apply {
            setImageResource(if (file.isDirectory) R.drawable.ic_folder_24 else R.drawable.ic_file_24)
            setColorFilter(
                MaterialColors.getColor(
                    this,
                    if (file.isDirectory) com.google.android.material.R.attr.colorOnPrimaryContainer
                    else com.google.android.material.R.attr.colorOnSurfaceVariant
                )
            )
            setPadding(dp(9), dp(9), dp(9), dp(9))
        }
        iconBg.addView(iconView, ViewGroup.LayoutParams(-1, -1))
        row.addView(iconBg, LinearLayout.LayoutParams(dp(42), dp(42)).apply { marginEnd = dp(12) })

        val infoCol = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val nameView = TextView(activity).apply {
            text = file.name
            textSize = 15.5f
            setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface))
            setSingleLine(true)
        }
        val metaText = if (file.isDirectory) {
            val childCount = file.listFiles()?.size ?: 0
            "$childCount 项 · ${dateFormat.format(Date(file.lastModified()))}"
        } else {
            "${KeepAlive.formatBytes(file.length())} · ${dateFormat.format(Date(file.lastModified()))}"
        }
        val metaView = TextView(activity).apply {
            text = metaText
            textSize = 12f
            setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant))
            setPadding(0, dp(2), 0, 0)
        }
        infoCol.addView(nameView)
        infoCol.addView(metaView)
        row.addView(infoCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val moreBtn = ImageButton(activity).apply {
            setImageResource(R.drawable.ic_more_vert_24)
            setColorFilter(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant))
            setBackgroundResource(borderlessRipple)
            scaleType = ImageView.ScaleType.CENTER
            contentDescription = "更多操作"
            setOnClickListener { showItemMenu(file) }
        }
        row.addView(moreBtn, LinearLayout.LayoutParams(dp(40), dp(40)))
        return row
    }

    private fun isLikelyTextFile(file: File): Boolean {
        val ext = file.name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (ext in setOf("toml", "json", "jsonl", "txt", "log", "md", "xml", "yaml", "yml", "conf", "ini", "sh", "css", "js", "ts", "html", "cs", "kt", "java", "py", "properties", "env", "csv")) {
            return true
        }
        if (file.length() == 0L) return true
        if (file.length() > 512 * 1024) return false
        return try {
            FileInputStream(file).use { fis ->
                val buf = ByteArray(1024)
                val n = fis.read(buf)
                if (n <= 0) true else (0 until n).none { buf[it] == 0.toByte() }
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun openFileSmart(file: File) {
        if (isLikelyTextFile(file) && file.length() <= 512 * 1024) {
            openEditor(file, truncate = false)
        } else {
            showItemMenu(file)
        }
    }

    private fun openEditor(file: File, truncate: Boolean) {
        try {
            val content = if (truncate && file.length() > 128 * 1024) {
                FileInputStream(file).use { fis ->
                    val buf = ByteArray(128 * 1024)
                    val read = fis.read(buf).coerceAtLeast(0)
                    String(buf, 0, read, StandardCharsets.UTF_8)
                }
            } else {
                file.readText(StandardCharsets.UTF_8)
            }
            editingFile = file
            editorDirty = false
            bindingEditor = true
            binding.tvEditorTitle.text = file.name
            binding.etEditorInput.setText(content)
            binding.etEditorInput.isEnabled = !truncate
            binding.btnEditorSave.visibility = if (truncate) View.GONE else View.VISIBLE
            bindingEditor = false
            updateEditorMeta(truncated = truncate)

            binding.fmBrowserPage.visibility = View.GONE
            binding.fmEditorPage.visibility = View.VISIBLE
        } catch (e: Exception) {
            toast("读取失败 · ${e.message}")
        }
    }

    private fun updateEditorMeta(truncated: Boolean = false) {
        val f = editingFile ?: return
        binding.tvEditorMeta.text = when {
            truncated -> "只读预览 (前 128KB)"
            editorDirty -> "未保存 · ${binding.etEditorInput.text.length} 字符"
            else -> "${KeepAlive.formatBytes(f.length())} · 已同步"
        }
    }

    private fun saveEditor() {
        val file = editingFile ?: return
        if (!isInsideSandbox(file)) {
            toast("路径超出允许范围")
            return
        }
        try {
            file.writeText(binding.etEditorInput.text.toString(), StandardCharsets.UTF_8)
            editorDirty = false
            updateEditorMeta()
            Bot.log("文件管理：已保存 ${file.name}")
            toast("已保存 ${file.name}")
        } catch (e: Exception) {
            toast("保存失败 · ${e.message}")
        }
    }

    private fun closeEditorWithGuard() {
        if (!editorDirty) {
            binding.fmEditorPage.visibility = View.GONE
            binding.fmBrowserPage.visibility = View.VISIBLE
            reload()
            return
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle("未保存的修改")
            .setMessage("当前文件有未保存的更改，是否先保存？")
            .setPositiveButton("保存并关闭") { _, _ ->
                saveEditor()
                binding.fmEditorPage.visibility = View.GONE
                binding.fmBrowserPage.visibility = View.VISIBLE
                reload()
            }
            .setNegativeButton("放弃修改") { _, _ ->
                editorDirty = false
                binding.fmEditorPage.visibility = View.GONE
                binding.fmBrowserPage.visibility = View.VISIBLE
                reload()
            }
            .setNeutralButton("取消", null)
            .show()
    }

    private fun showItemMenu(file: File) {
        val options = mutableListOf<Pair<String, () -> Unit>>()
        if (file.isDirectory) {
            options.add("打开文件夹" to {
                currentDir = file
                reload()
            })
        } else {
            if (file.length() <= 512 * 1024) {
                options.add("查看 / 编辑文本" to { openEditor(file, truncate = false) })
            } else {
                options.add("只读预览前 128KB" to { openEditor(file, truncate = true) })
            }
            options.add("导出到手机存储" to {
                pendingExportFile = file
                onRequestExport(file.name, guessMime(file.name))
            })
        }
        options.add("重命名" to { showRenameDialog(file) })
        options.add("复制绝对路径" to {
            val cm = activity.getSystemService(ClipboardManager::class.java)
            cm?.setPrimaryClip(ClipData.newPlainText("Path", file.absolutePath))
            toast("已复制路径")
        })
        options.add("删除" to { confirmDelete(file) })

        val labels = options.map { it.first }.toTypedArray()
        val subtitle = if (file.isDirectory) "目录" else KeepAlive.formatBytes(file.length())
        MaterialAlertDialogBuilder(activity)
            .setTitle("${file.name} ($subtitle)")
            .setItems(labels) { _, which -> options[which].second() }
            .show()
    }

    private fun guessMime(name: String): String {
        return when (name.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
            "toml", "txt", "log", "md", "conf", "ini" -> "text/plain"
            "json", "jsonl" -> "application/json"
            "zip" -> "application/zip"
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            else -> "application/octet-stream"
        }
    }

    private fun buildDialogInput(hintText: String, initialValue: String = ""): Pair<LinearLayout, EditText> {
        val wrap = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(12), dp(24), 0)
        }
        val til = TextInputLayout(activity).apply {
            hint = hintText
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
        }
        val edit = TextInputEditText(til.context).apply {
            setText(initialValue)
            setSelection(initialValue.length)
            setSingleLine(true)
        }
        til.addView(edit)
        wrap.addView(til, LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT))
        return wrap to edit
    }

    private fun showCreateDialog() {
        val items = arrayOf("新建文本文件", "新建文件夹")
        MaterialAlertDialogBuilder(activity)
            .setTitle("新建")
            .setItems(items) { _, which ->
                val isDir = which == 1
                val (container, input) = buildDialogInput(if (isDir) "文件夹名称" else "文件名（例如 config.toml）")
                MaterialAlertDialogBuilder(activity)
                    .setTitle(if (isDir) "新建文件夹" else "新建文件")
                    .setView(container)
                    .setPositiveButton("创建") { _, _ ->
                        val name = input.text.toString().trim()
                        if (name.isEmpty() || name.contains('/') || name == "." || name == "..") {
                            toast("名称无效")
                            return@setPositiveButton
                        }
                        val target = File(currentDir, name)
                        if (!isInsideSandbox(target)) {
                            toast("路径超出允许范围")
                            return@setPositiveButton
                        }
                        if (target.exists()) {
                            toast("同名项已存在")
                            return@setPositiveButton
                        }
                        val ok = try {
                            if (isDir) target.mkdirs() else target.createNewFile()
                        } catch (_: Exception) {
                            false
                        }
                        if (ok) {
                            Bot.log("文件管理：新建${if (isDir) "目录" else "文件"} $name")
                            reload()
                            if (!isDir) openEditor(target, truncate = false)
                        } else {
                            toast("创建失败")
                        }
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
            .show()
    }

    private fun showRenameDialog(file: File) {
        val (container, input) = buildDialogInput("新名称", file.name)
        MaterialAlertDialogBuilder(activity)
            .setTitle("重命名")
            .setView(container)
            .setPositiveButton("确定") { _, _ ->
                val newName = input.text.toString().trim()
                if (newName.isEmpty() || newName.contains('/') || newName == "." || newName == "..") {
                    toast("名称无效")
                    return@setPositiveButton
                }
                val dest = File(file.parentFile, newName)
                if (!isInsideSandbox(dest)) {
                    toast("路径超出允许范围")
                    return@setPositiveButton
                }
                if (dest.exists()) {
                    toast("目标名称已存在")
                    return@setPositiveButton
                }
                if (file.renameTo(dest)) {
                    Bot.log("文件管理：重命名 ${file.name} -> $newName")
                    reload()
                } else {
                    toast("重命名失败")
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun confirmDelete(file: File) {
        val msg = if (file.isDirectory) {
            "确定递归删除文件夹「${file.name}」及其内部所有文件吗？此操作不可恢复。"
        } else {
            "确定删除文件「${file.name}」吗？此操作不可恢复。"
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle("确认删除")
            .setMessage(msg)
            .setPositiveButton("删除") { _, _ ->
                val ok = try {
                    file.deleteRecursively()
                } catch (_: Exception) {
                    false
                }
                if (ok) {
                    Bot.log("文件管理：已删除 ${file.name}")
                    toast("已删除 ${file.name}")
                    reload()
                } else {
                    toast("删除失败")
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    fun handleUploadResult(data: Intent?) {
        if (data == null) return
        val uris = mutableListOf<Uri>()
        val clip = data.clipData
        if (clip != null) {
            for (i in 0 until clip.itemCount) {
                clip.getItemAt(i)?.uri?.let { uris.add(it) }
            }
        } else {
            data.data?.let { uris.add(it) }
        }
        if (uris.isEmpty()) return

        val destDir = currentDir
        toast("正在导入 ${uris.size} 个文件…")
        Thread {
            var success = 0
            val names = mutableListOf<String>()
            for (uri in uris) {
                try {
                    val fileName = resolveDisplayName(uri)
                        .replace('/', '_')
                        .ifEmpty { "upload_${System.currentTimeMillis()}" }
                    val dest = File(destDir, fileName)
                    if (!isInsideSandbox(dest)) continue
                    activity.contentResolver.openInputStream(uri)?.use { input ->
                        FileOutputStream(dest).use { output ->
                            input.copyTo(output, 65536)
                        }
                    } ?: continue
                    success++
                    names.add(fileName)
                } catch (_: Exception) {
                }
            }
            activity.runOnUiThread {
                if (activity.isDestroyed) return@runOnUiThread
                if (success > 0) {
                    Bot.log("文件管理：已上传 $success 个文件 (${names.take(3).joinToString(", ")})")
                    toast("成功上传 $success 个文件")
                    reload()
                } else {
                    toast("上传失败")
                }
            }
        }.start()
    }

    fun handleExportResult(destUri: Uri?) {
        val src = pendingExportFile ?: return
        pendingExportFile = null
        if (destUri == null) return
        toast("正在导出 ${src.name}…")
        Thread {
            val ok = try {
                FileInputStream(src).use { input ->
                    activity.contentResolver.openOutputStream(destUri)?.use { output ->
                        input.copyTo(output, 65536)
                    } ?: return@use false
                    true
                }
            } catch (_: Exception) {
                false
            }
            activity.runOnUiThread {
                if (activity.isDestroyed) return@runOnUiThread
                if (ok) {
                    Bot.log("文件管理：已导出 ${src.name}")
                    toast("已导出 ${src.name}")
                } else {
                    toast("导出失败")
                }
            }
        }.start()
    }

    private fun resolveDisplayName(uri: Uri): String {
        try {
            activity.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val name = cursor.getString(idx)
                        if (!name.isNullOrBlank()) return name.trim()
                    }
                }
            }
        } catch (_: Exception) {
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.trim().orEmpty()
    }
}
