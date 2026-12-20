package com.amstudio.app

import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.amstudio.app.databinding.ActivityMainBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding
    private lateinit var adapter: LayerAdapter
    private var scene: SceneDoc? = null
    private var pendingReplaceLayer: LayerItem? = null
    private var pendingReplaceAll: Boolean = false

    private val pickXml = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) loadXmlUri(uri)
    }

    private val pickZip = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) loadZipUri(uri)
    }

    private val pickPhoto = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) applyPickedPhoto(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        adapter = LayerAdapter(
            onClick = { layer -> showLayerEditor(layer) },
            onToggle = { layer, visible ->
                layer.visible = visible
                binding.previewView.invalidate()
            },
        )
        binding.rvLayers.layoutManager = LinearLayoutManager(this)
        binding.rvLayers.adapter = adapter

        binding.previewView.onTimeTick = { ms ->
            val total = scene?.totalTimeMs ?: 4000L
            binding.seekTime.progress = ms.toInt()
            binding.tvTime.text = String.format("%.1f/%.1fs", ms / 1000f, total / 1000f)
        }

        binding.btnPlay.setOnClickListener {
            val next = !binding.previewView.playing
            binding.previewView.setPlayingState(next)
            binding.btnPlay.text = if (next) "Pause" else "Play"
        }

        binding.seekTime.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                binding.previewView.setPlayingState(false)
                binding.btnPlay.text = "Play"
                binding.previewView.timeMs = progress.toLong()
                binding.previewView.invalidate()
                val total = scene?.totalTimeMs ?: 4000L
                binding.tvTime.text = String.format("%.1f/%.1fs", progress / 1000f, total / 1000f)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        binding.btnImport.setOnClickListener { showImportMenu() }
        binding.btnExport.setOnClickListener { showExportDialog() }

        applyScene(XmlSceneParser.parse(XmlSceneParser.demoXml()))
    }

    private fun applyScene(newScene: SceneDoc) {
        scene?.bitmaps?.values?.forEach { if (!it.isRecycled) it.recycle() }
        scene = newScene
        binding.tvTitle.text = newScene.title
        binding.tvMeta.text = "${newScene.width}×${newScene.height} · ${newScene.fps}fps"
        binding.tvLayerCount.text = "${newScene.layers.size} layer"
        binding.seekTime.max = newScene.totalTimeMs.toInt()
        binding.seekTime.progress = 0
        binding.tvTime.text = String.format("0.0/%.1fs", newScene.totalTimeMs / 1000f)
        adapter.submit(newScene.layers)
        binding.previewView.scene = newScene
        binding.previewView.setPlayingState(true)
        binding.btnPlay.text = "Pause"
    }

    private fun showImportMenu() {
        val options = arrayOf("Link Preset Alight Motion", "File ZIP / .amproj", "File XML Lokal", "Demo Bawaan")
        MaterialAlertDialogBuilder(this)
            .setTitle("Import Preset")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> showLinkDialog()
                    1 -> pickZip.launch(arrayOf("application/zip", "*/*"))
                    2 -> pickXml.launch(arrayOf("application/xml", "text/xml", "*/*"))
                    3 -> applyScene(XmlSceneParser.parse(XmlSceneParser.demoXml()))
                }
            }
            .show()
    }

    private fun showLinkDialog() {
        val input = EditText(this).apply {
            hint = "https://alightcreative.com/am/share/u/.../p/..."
            setSingleLine(true)
            setPadding(48, 32, 48, 32)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Import Link Preset")
            .setView(input)
            .setNegativeButton("Batal", null)
            .setPositiveButton("Import") { _, _ ->
                val url = input.text.toString().trim()
                if (url.isNotEmpty()) loadShareLink(url)
            }
            .show()
    }

    private fun loadShareLink(url: String) {
        val progressDialog = MaterialAlertDialogBuilder(this)
            .setTitle("Mengimpor Preset")
            .setMessage("Menyiapkan...")
            .setCancelable(false)
            .show()

        lifecycleScope.launch {
            try {
                val imported = withContext(Dispatchers.IO) {
                    PresetImporter.importFromShareLink(this@MainActivity, url) { status ->
                        runOnUiThread { progressDialog.setMessage(status) }
                    }
                }
                progressDialog.dismiss()
                applyScene(imported)
                toast("Berhasil memuat ${imported.layers.size} layer, ${imported.bitmaps.size} foto")
            } catch (e: Exception) {
                progressDialog.dismiss()
                toast(e.message ?: "Gagal memuat preset")
            }
        }
    }

    private fun loadZipUri(uri: Uri) {
        val progressDialog = MaterialAlertDialogBuilder(this)
            .setTitle("Membuka ZIP")
            .setMessage("Mengekstrak...")
            .setCancelable(false)
            .show()
        lifecycleScope.launch {
            try {
                val imported = withContext(Dispatchers.IO) {
                    PresetImporter.importFromZipUri(this@MainActivity, uri) { status ->
                        runOnUiThread { progressDialog.setMessage(status) }
                    }
                }
                progressDialog.dismiss()
                applyScene(imported)
                toast("ZIP dimuat: ${imported.bitmaps.size} foto")
            } catch (e: Exception) {
                progressDialog.dismiss()
                toast(e.message ?: "Gagal membuka ZIP")
            }
        }
    }

    private fun loadXmlUri(uri: Uri) {
        lifecycleScope.launch {
            try {
                val xml = withContext(Dispatchers.IO) {
                    contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                        ?: error("File XML kosong")
                }
                applyScene(XmlSceneParser.parse(xml))
                toast("XML dimuat")
            } catch (e: Exception) {
                toast(e.message ?: "Gagal membaca XML")
            }
        }
    }

    private fun showLayerEditor(layer: LayerItem) {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, pad / 2)
        }

        val info = TextView(this).apply {
            text = "${layer.kind.uppercase()} · ${layer.effects.size} efek"
            setTextColor(getColor(R.color.text_muted))
            textSize = 12f
        }
        container.addView(info)

        val syncCheck = CheckBox(this).apply {
            text = "Ganti semua layer dengan foto sama"
            isChecked = layer.mediaUri.isNotBlank() || layer.mediaFilename.isNotBlank()
        }
        if (layer.kind == "image" || layer.kind == "video" || layer.kind == "rect") {
            container.addView(syncCheck)
        }

        val textEdit = if (layer.kind == "text") {
            EditText(this).apply {
                setText(layer.text)
                hint = "Isi teks"
            }.also { container.addView(it) }
        } else null

        val scaleLabel = TextView(this).apply {
            text = String.format("Scale: %.2fx", layer.userScale)
            setTextColor(getColor(R.color.text_primary))
            setPadding(0, 16, 0, 4)
        }
        val scaleBar = SeekBar(this).apply {
            max = 200
            progress = (layer.userScale * 100f).toInt().coerceIn(10, 200)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) {
                    layer.userScale = (p.coerceAtLeast(10)) / 100f
                    scaleLabel.text = String.format("Scale: %.2fx", layer.userScale)
                    binding.previewView.invalidate()
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        container.addView(scaleLabel)
        container.addView(scaleBar)

        val opLabel = TextView(this).apply {
            text = "Opacity: ${(layer.userOpacity * 100).toInt()}%"
            setTextColor(getColor(R.color.text_primary))
            setPadding(0, 12, 0, 4)
        }
        val opBar = SeekBar(this).apply {
            max = 100
            progress = (layer.userOpacity * 100f).toInt().coerceIn(0, 100)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) {
                    layer.userOpacity = p / 100f
                    opLabel.text = "Opacity: $p%"
                    binding.previewView.invalidate()
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        container.addView(opLabel)
        container.addView(opBar)

        val rotLabel = TextView(this).apply {
            text = "Rotation: ${layer.userRotation.toInt()}°"
            setTextColor(getColor(R.color.text_primary))
            setPadding(0, 12, 0, 4)
        }
        val rotBar = SeekBar(this).apply {
            max = 360
            progress = (layer.userRotation + 180f).toInt().coerceIn(0, 360)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) {
                    layer.userRotation = (p - 180).toFloat()
                    rotLabel.text = "Rotation: ${layer.userRotation.toInt()}°"
                    binding.previewView.invalidate()
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        container.addView(rotLabel)
        container.addView(rotBar)

        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(layer.label)
            .setView(container)
            .setPositiveButton("Selesai") { _, _ ->
                if (textEdit != null) {
                    layer.text = textEdit.text.toString()
                    binding.previewView.invalidate()
                }
                adapter.notifyDataSetChanged()
            }

        if (layer.kind == "image" || layer.kind == "video" || layer.kind == "rect") {
            builder.setNeutralButton("Ganti Foto") { _, _ ->
                pendingReplaceLayer = layer
                pendingReplaceAll = syncCheck.isChecked
                pickPhoto.launch("image/*")
            }
        }
        builder.show()
    }

    private fun applyPickedPhoto(uri: Uri) {
        val target = pendingReplaceLayer ?: return
        val active = scene ?: return
        val replaceAll = pendingReplaceAll
        lifecycleScope.launch {
            val bmp = withContext(Dispatchers.IO) { PresetImporter.decodeScaledUri(this@MainActivity, uri, 1280) }
            if (bmp == null) {
                toast("Gagal membaca gambar")
                return@launch
            }
            val key = "override_${System.currentTimeMillis()}"
            active.bitmaps[key] = bmp
            var count = 0
            if (replaceAll && (target.mediaUri.isNotBlank() || target.mediaFilename.isNotBlank())) {
                for (item in active.layers) {
                    val sameUri = target.mediaUri.isNotBlank() && item.mediaUri == target.mediaUri
                    val sameFile = target.mediaFilename.isNotBlank() && item.mediaFilename == target.mediaFilename
                    if (item.id == target.id || sameUri || sameFile) {
                        item.kind = "image"
                        item.overrideBitmapKey = key
                        count += 1
                    }
                }
            } else {
                target.kind = "image"
                target.overrideBitmapKey = key
                count = 1
            }
            adapter.notifyDataSetChanged()
            binding.previewView.invalidate()
            toast("Foto diganti pada $count layer")
        }
    }

    private fun showExportDialog() {
        val active = scene ?: return
        val presets = arrayOf("1080p · 60fps (MP4)", "720p · 60fps (MP4)", "1080p · 30fps (MP4)")
        MaterialAlertDialogBuilder(this)
            .setTitle("Export Video Native")
            .setItems(presets) { _, which ->
                val isPortrait = active.height >= active.width
                val (w, h, fps) = when (which) {
                    0 -> if (isPortrait) Triple(1080, 1920, 60) else Triple(1920, 1080, 60)
                    1 -> if (isPortrait) Triple(720, 1280, 60) else Triple(1280, 720, 60)
                    else -> if (isPortrait) Triple(1080, 1920, 30) else Triple(1920, 1080, 30)
                }
                startExport(active, w, h, fps)
            }
            .show()
    }

    private fun startExport(active: SceneDoc, w: Int, h: Int, fps: Int) {
        binding.previewView.setPlayingState(false)
        binding.btnPlay.text = "Play"
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            setPadding(48, 32, 48, 16)
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle("Merender ${w}×${h} @ ${fps}fps")
            .setMessage("0%")
            .setView(bar)
            .setCancelable(false)
            .show()

        lifecycleScope.launch {
            try {
                val outName = withContext(Dispatchers.IO) {
                    VideoExporter.exportMp4(this@MainActivity, active, w, h, fps) { p ->
                        val pct = (p * 100f).toInt().coerceIn(0, 100)
                        runOnUiThread {
                            bar.progress = pct
                            dialog.setMessage("$pct%")
                        }
                    }
                }
                dialog.dismiss()
                toast("Tersimpan di Movies/AMPresetStudio/$outName")
            } catch (e: Exception) {
                dialog.dismiss()
                toast(e.message ?: "Export gagal")
            }
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private class LayerAdapter(
        private val onClick: (LayerItem) -> Unit,
        private val onToggle: (LayerItem, Boolean) -> Unit,
    ) : RecyclerView.Adapter<LayerAdapter.Holder>() {
        private val items = mutableListOf<LayerItem>()

        fun submit(list: List<LayerItem>) {
            items.clear()
            items.addAll(list)
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.item_layer, parent, false)
            return Holder(view)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = items[position]
            holder.colorDot.setBackgroundColor(item.fillColor)
            holder.title.text = item.label
            holder.sub.text = "${item.kind} · ${item.effects.size} fx"
            holder.cb.setOnCheckedChangeListener(null)
            holder.cb.isChecked = item.visible
            holder.cb.setOnCheckedChangeListener { _, checked -> onToggle(item, checked) }
            holder.itemView.setOnClickListener { onClick(item) }
        }

        class Holder(view: View) : RecyclerView.ViewHolder(view) {
            val colorDot: View = view.findViewById(R.id.colorDot)
            val title: TextView = view.findViewById(R.id.tvLayerTitle)
            val sub: TextView = view.findViewById(R.id.tvLayerSub)
            val cb: CheckBox = view.findViewById(R.id.cbVisible)
        }
    }
}
