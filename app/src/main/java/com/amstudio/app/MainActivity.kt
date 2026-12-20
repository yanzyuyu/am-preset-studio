package com.amstudio.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.amstudio.app.databinding.ActivityMainBinding
import com.amstudio.app.databinding.SheetLayerEditorBinding
import com.amstudio.engine.AmMigrationBrain
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import com.google.android.material.tabs.TabLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding
    private lateinit var slotAdapter: MediaSlotAdapter
    private lateinit var layerAdapter: LayerAdapter

    private var scene: SceneDoc? = null
    private var mediaSlots: List<MediaSlot> = emptyList()
    private var activeTab = 0
    private var activeFilter = FilterKind.ALL
    private var pendingSlot: MediaSlot? = null
    private var pendingLayer: LayerItem? = null
    private var pendingReplaceAll = true
    private var mediaPlayer: MediaPlayer? = null
    private var muted = false
    private var lastTickMs = 0L
    private var resumePlay = false

    private enum class FilterKind { ALL, MEDIA, TEXT, CC }

    private val pickXml = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) loadXmlUri(uri)
    }

    private val pickZip = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) loadZipUri(uri)
    }

    private val pickAudio = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) loadAudioUri(uri)
    }

    private val pickSinglePhoto = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) applyPickedPhoto(uri)
    }

    private val pickMultiPhotos = registerForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.isNotEmpty()) applyMultiplePhotos(uris)
    }

    private val saveXmlDoc = registerForActivityResult(ActivityResultContracts.CreateDocument("application/xml")) { uri ->
        val active = scene ?: return@registerForActivityResult
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            runCatching {
                val outXml = XmlSceneParser.exportModifiedXml(active)
                withContext(Dispatchers.IO) {
                    contentResolver.openOutputStream(uri)?.use { it.write(outXml.toByteArray(Charsets.UTF_8)) }
                }
            }.onSuccess {
                toast("XML disimpan")
            }.onFailure { err ->
                toast(err.message ?: "Gagal menyimpan XML")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        slotAdapter = MediaSlotAdapter(
            onReplace = { slot ->
                pendingSlot = slot
                pendingLayer = null
                pendingReplaceAll = true
                pickSinglePhoto.launch("image/*")
            },
            resolveThumb = { slot ->
                val active = scene
                if (active != null) binding.previewView.mediaRepo.findBitmapForSlot(slot, active) else null
            },
        )

        layerAdapter = LayerAdapter(
            onClick = { layer -> showLayerEditor(layer) },
            onToggle = { layer, visible ->
                layer.visible = visible
                binding.previewView.refreshSceneEdits()
            },
        )

        binding.rvPanel.layoutManager = LinearLayoutManager(this)
        binding.rvPanel.adapter = slotAdapter

        binding.previewView.onTimeTick = { ms ->
            if (ms + 500L < lastTickMs && binding.previewView.playing) {
                runCatching { mediaPlayer?.seekTo(ms.toInt()) }
            }
            lastTickMs = ms
            val total = scene?.totalTimeMs ?: 4000L
            val capped = ms.toFloat().coerceIn(0f, total.toFloat())
            binding.seekTime.value = capped
            binding.tvTime.text = String.format("%.1f/%.1fs", ms / 1000f, total / 1000f)
        }

        binding.btnPlay.setOnClickListener {
            val next = !binding.previewView.playing
            binding.previewView.setPlayingState(next)
            binding.btnPlay.setImageResource(if (next) R.drawable.ic_pause else R.drawable.ic_play)
            syncAudioPlayback(next)
        }

        binding.btnMute.setOnClickListener {
            muted = !muted
            binding.btnMute.setImageResource(if (muted) R.drawable.ic_volume_off else R.drawable.ic_volume_on)
            val vol = if (muted) 0f else 1f
            runCatching { mediaPlayer?.setVolume(vol, vol) }
        }

        binding.seekTime.addOnChangeListener { _, value, fromUser ->
            if (!fromUser) return@addOnChangeListener
            binding.previewView.setPlayingState(false)
            binding.btnPlay.setImageResource(R.drawable.ic_play)
            val targetMs = value.toLong()
            binding.previewView.seekToMs(targetMs)
            val total = scene?.totalTimeMs ?: 4000L
            binding.tvTime.text = String.format("%.1f/%.1fs", targetMs / 1000f, total / 1000f)
            runCatching {
                mediaPlayer?.pause()
                mediaPlayer?.seekTo(targetMs.toInt())
            }
        }

        binding.tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab?) {
                activeTab = tab?.position ?: 0
                updatePanelMode()
            }
            override fun onTabUnselected(tab: TabLayout.Tab?) {}
            override fun onTabReselected(tab: TabLayout.Tab?) {}
        })

        binding.chipGroupFilter.setOnCheckedStateChangeListener { _, checkedIds ->
            activeFilter = when (checkedIds.firstOrNull()) {
                R.id.chipMedia -> FilterKind.MEDIA
                R.id.chipText -> FilterKind.TEXT
                R.id.chipCc -> FilterKind.CC
                else -> FilterKind.ALL
            }
            refreshLayerList()
        }

        binding.btnFillAllPhotos.setOnClickListener {
            if (mediaSlots.isEmpty()) {
                toast("Belum ada slot foto di preset ini")
                return@setOnClickListener
            }
            pickMultiPhotos.launch("image/*")
        }

        binding.btnImport.setOnClickListener { showImportMenu() }
        binding.btnExport.setOnClickListener { showExportMenu() }

        CrashGuard.consumeLastCrash(this)?.let { trace -> showCrashReport(trace) }

        val handledIntent = handleIncomingIntent(intent)
        if (!handledIntent) {
            runCatching { XmlSceneParser.parse(XmlSceneParser.demoXml(), AmMigrationBrain.get(this)) }
                .onSuccess { applyScene(it) }
                .onFailure { err -> toast(err.message ?: "Gagal memuat demo") }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?): Boolean {
        if (intent == null) return false
        when (intent.action) {
            Intent.ACTION_SEND -> {
                val shared = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
                if (shared.isNotBlank() && PresetImporter.extractUrlFromText(shared) != null) {
                    loadShareLink(shared)
                    return true
                }
            }
            Intent.ACTION_VIEW -> {
                val uri = intent.data ?: return false
                val mime = intent.type.orEmpty().lowercase()
                val name = uri.lastPathSegment.orEmpty().lowercase()
                if (mime.contains("zip") || name.endsWith(".zip") || name.endsWith(".amproj")) {
                    loadZipUri(uri)
                } else {
                    loadXmlUri(uri)
                }
                return true
            }
        }
        return false
    }

    private fun showCrashReport(trace: String) {
        MaterialAlertDialogBuilder(this)
            .setTitle("Log Crash Sebelumnya")
            .setMessage(trace.take(1200))
            .setPositiveButton("Salin") { _, _ ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("crash_log", trace))
                toast("Log disalin")
            }
            .setNegativeButton("Tutup", null)
            .show()
    }

    private fun applyScene(newScene: SceneDoc) {
        scene = newScene
        mediaSlots = newScene.collectMediaSlots()
        binding.tvTitle.text = newScene.title
        binding.tvMeta.text = "${newScene.width}×${newScene.height} · ${newScene.fps}fps"
        binding.seekTime.valueFrom = 0f
        binding.seekTime.valueTo = newScene.totalTimeMs.toFloat().coerceAtLeast(500f)
        binding.seekTime.value = 0f
        binding.tvTime.text = String.format("0.0/%.1fs", newScene.totalTimeMs / 1000f)
        binding.tvSlotCount.text = "${mediaSlots.size} slot foto · ${binding.previewView.mediaRepo.bitmapCount()} terisi"
        slotAdapter.submit(mediaSlots)
        refreshLayerList()
        updatePanelMode()
        prepareAudioIfAvailable()
        binding.previewView.setScene(newScene)
        binding.previewView.setPlayingState(true)
        binding.btnPlay.setImageResource(R.drawable.ic_pause)
    }

    private fun updatePanelMode() {
        if (activeTab == 0) {
            binding.slotActionBar.visibility = View.VISIBLE
            binding.elementFilterBar.visibility = View.GONE
            binding.rvPanel.adapter = slotAdapter
        } else {
            binding.slotActionBar.visibility = View.GONE
            binding.elementFilterBar.visibility = View.VISIBLE
            binding.rvPanel.adapter = layerAdapter
        }
    }

    private fun refreshLayerList() {
        val all = scene?.allLayersFlattened().orEmpty()
        val filtered = when (activeFilter) {
            FilterKind.ALL -> all
            FilterKind.MEDIA -> all.filter { it.kind == "image" || it.kind == "video" }
            FilterKind.TEXT -> all.filter { it.kind == "text" }
            FilterKind.CC -> all.filter { it.hasLiftEffect() || it.effects.isNotEmpty() }
        }
        layerAdapter.submit(filtered)
    }

    private fun prepareAudioIfAvailable() {
        runCatching {
            mediaPlayer?.release()
            mediaPlayer = null
        }
        val file = binding.previewView.mediaRepo.audioFile ?: return
        if (!file.exists()) return
        runCatching {
            mediaPlayer = MediaPlayer().apply {
                setDataSource(file.absolutePath)
                isLooping = true
                val vol = if (muted) 0f else 1f
                setVolume(vol, vol)
                prepare()
                if (binding.previewView.playing) start()
            }
        }
    }

    private fun syncAudioPlayback(play: Boolean) {
        val mp = mediaPlayer ?: return
        runCatching {
            if (play) {
                mp.seekTo(binding.seekTime.value.toInt())
                mp.start()
            } else {
                mp.pause()
            }
        }
    }

    private fun showImportMenu() {
        val options = arrayOf(
            "Link Preset Alight Motion",
            "File ZIP / .amproj",
            "File XML Lokal",
            "Pilih Lagu / Audio",
            "Demo Bawaan",
            "Tentang & Lisensi",
        )
        MaterialAlertDialogBuilder(this)
            .setTitle("Import")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> showLinkDialog()
                    1 -> pickZip.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
                    2 -> pickXml.launch(arrayOf("application/xml", "text/xml", "*/*"))
                    3 -> pickAudio.launch("audio/*")
                    4 -> {
                        binding.previewView.mediaRepo.clear()
                        applyScene(XmlSceneParser.parse(XmlSceneParser.demoXml(), AmMigrationBrain.get(this)))
                    }
                    5 -> showLicenseDialog()
                }
            }
            .show()
    }

    private fun showLicenseDialog() {
        val notice = runCatching {
            assets.open("NOTICE.txt").bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrElse {
            "AM Preset Studio includes rendering engine and effect migration components based on AbsentMotion (https://github.com/Comett1225/AbsentMotion), licensed under the Apache License, Version 2.0."
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Tentang & Lisensi")
            .setMessage(notice)
            .setPositiveButton("Tutup", null)
            .show()
    }

    private fun showLinkDialog() {
        val input = android.widget.EditText(this).apply {
            hint = "https://alightcreative.com/am/share/u/.../p/..."
            setPadding(48, 32, 48, 32)
            setTextColor(getColor(R.color.text_primary))
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Import Link Preset")
            .setView(input)
            .setNegativeButton("Batal", null)
            .setPositiveButton("Import") { _, _ ->
                val raw = input.text.toString().trim()
                if (raw.isNotEmpty()) loadShareLink(raw)
            }
            .show()
    }

    private fun loadShareLink(rawUrl: String) {
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle("Mengimpor Preset")
            .setMessage("Menyiapkan...")
            .setCancelable(false)
            .show()

        lifecycleScope.launch {
            try {
                val imported = withContext(Dispatchers.IO) {
                    PresetImporter.importFromShareLink(this@MainActivity, rawUrl, binding.previewView.mediaRepo) { msg ->
                        runOnUiThread { dialog.setMessage(msg) }
                    }
                }
                dialog.dismiss()
                applyScene(imported)
                toast("Dimuat: ${imported.layers.size} layer, ${binding.previewView.mediaRepo.bitmapCount()} media")
            } catch (err: Exception) {
                dialog.dismiss()
                toast(err.message ?: "Gagal memuat preset")
            }
        }
    }

    private fun loadZipUri(uri: Uri) {
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle("Membuka ZIP")
            .setMessage("Mengekstrak...")
            .setCancelable(false)
            .show()

        lifecycleScope.launch {
            try {
                val imported = withContext(Dispatchers.IO) {
                    PresetImporter.importFromZipUri(this@MainActivity, uri, binding.previewView.mediaRepo) { msg ->
                        runOnUiThread { dialog.setMessage(msg) }
                    }
                }
                dialog.dismiss()
                applyScene(imported)
                toast("ZIP dimuat: ${binding.previewView.mediaRepo.bitmapCount()} media")
            } catch (err: Exception) {
                dialog.dismiss()
                toast(err.message ?: "Gagal membuka ZIP")
            }
        }
    }

    private fun loadXmlUri(uri: Uri) {
        lifecycleScope.launch {
            try {
                val xml = withContext(Dispatchers.IO) {
                    contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                        ?: error("File XML kosong")
                }
                binding.previewView.mediaRepo.clear()
                applyScene(XmlSceneParser.parse(xml, AmMigrationBrain.get(this@MainActivity)))
                toast("XML dimuat")
            } catch (err: Exception) {
                toast(err.message ?: "Gagal membaca XML")
            }
        }
    }

    private fun loadAudioUri(uri: Uri) {
        lifecycleScope.launch {
            runCatching {
                val dest = File(cacheDir, "audio_${System.currentTimeMillis()}.audio")
                withContext(Dispatchers.IO) {
                    contentResolver.openInputStream(uri)?.use { inp ->
                        dest.outputStream().use { out -> inp.copyTo(out) }
                    } ?: error("Audio gagal dibaca")
                }
                binding.previewView.mediaRepo.audioFile = dest
                prepareAudioIfAvailable()
            }.onSuccess {
                toast("Audio dipasang")
            }.onFailure { err ->
                toast(err.message ?: "Gagal memuat audio")
            }
        }
    }

    private fun applyPickedPhoto(uri: Uri) {
        val active = scene ?: return
        lifecycleScope.launch {
            val bmp = withContext(Dispatchers.IO) { MediaRepository.decodeUprightBitmap(this@MainActivity, uri, 2048) }
            if (bmp == null) {
                toast("Gagal membaca foto")
                return@launch
            }
            val key = "override_${System.currentTimeMillis()}.png"
            binding.previewView.mediaRepo.putBitmap(key, bmp)

            val slot = pendingSlot
            val target = pendingLayer
            var replaced = 0

            if (slot != null) {
                for (layer in active.allLayersFlattened()) {
                    if (layer.id in slot.layerIds) {
                        layer.overrideMediaKey = key
                        replaced += 1
                    }
                }
            } else if (target != null) {
                if (pendingReplaceAll && (target.mediaUri.isNotBlank() || target.mediaFilename.isNotBlank())) {
                    val targetKey = target.slotKey()
                    for (layer in active.allLayersFlattened()) {
                        if (layer.id == target.id || layer.slotKey() == targetKey) {
                            layer.kind = "image"
                            layer.overrideMediaKey = key
                            replaced += 1
                        }
                    }
                } else {
                    target.kind = "image"
                    target.overrideMediaKey = key
                    replaced = 1
                }
            }

            binding.tvSlotCount.text = "${mediaSlots.size} slot foto · ${binding.previewView.mediaRepo.bitmapCount()} terisi"
            slotAdapter.notifyDataSetChanged()
            refreshLayerList()
            binding.previewView.refreshSceneEdits()
            toast("Foto diganti pada $replaced layer")
        }
    }

    private fun applyMultiplePhotos(uris: List<Uri>) {
        val active = scene ?: return
        val baseSlots = mediaSlots.filter { !it.isOverlayBlend }.ifEmpty { mediaSlots }
        if (baseSlots.isEmpty()) return
        lifecycleScope.launch {
            var filled = 0
            withContext(Dispatchers.IO) {
                baseSlots.forEachIndexed { idx, slot ->
                    val uri = uris.getOrNull(idx) ?: return@forEachIndexed
                    val bmp = MediaRepository.decodeUprightBitmap(this@MainActivity, uri, 2048) ?: return@forEachIndexed
                    val key = "bulk_${System.currentTimeMillis()}_$idx.png"
                    binding.previewView.mediaRepo.putBitmap(key, bmp)
                    for (layer in active.allLayersFlattened()) {
                        if (layer.id in slot.layerIds) {
                            layer.overrideMediaKey = key
                        }
                    }
                    filled += 1
                }
            }
            binding.tvSlotCount.text = "${mediaSlots.size} slot foto · ${binding.previewView.mediaRepo.bitmapCount()} terisi"
            slotAdapter.notifyDataSetChanged()
            binding.previewView.refreshSceneEdits()
            toast("$filled slot foto terisi")
        }
    }

    private fun showLayerEditor(layer: LayerItem) {
        val sheet = BottomSheetDialog(this)
        val sb = SheetLayerEditorBinding.inflate(layoutInflater)
        sheet.setContentView(sb.root)

        sb.tvSheetTitle.text = layer.label
        sb.tvSheetMeta.text = "${layer.kind.uppercase()} · ${(layer.startTimeMs / 1000f)}s–${(layer.endTimeMs / 1000f)}s · ${layer.blend}"

        if (layer.kind == "image" || layer.kind == "video" || layer.kind == "rect") {
            sb.mediaActionsBox.visibility = View.VISIBLE
            sb.cbReplaceMatching.isChecked = layer.mediaUri.isNotBlank() || layer.mediaFilename.isNotBlank()
            sb.btnSheetReplacePhoto.setOnClickListener {
                pendingSlot = null
                pendingLayer = layer
                pendingReplaceAll = sb.cbReplaceMatching.isChecked
                sheet.dismiss()
                pickSinglePhoto.launch("image/*")
            }
            sb.btnSheetResetPhoto.setOnClickListener {
                layer.overrideMediaKey = null
                slotAdapter.notifyDataSetChanged()
                binding.previewView.refreshSceneEdits()
                toast("Foto direset")
            }
        }

        if (layer.kind == "text") {
            sb.textEditorBox.visibility = View.VISIBLE
            sb.etLayerText.setText(layer.text)
            sb.etLayerText.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    layer.text = s?.toString().orEmpty()
                    layer.textEdited = true
                    binding.previewView.refreshSceneEdits()
                }
                override fun afterTextChanged(s: Editable?) {}
            })
            sb.sliderFontSize.value = layer.textSizePx.coerceIn(16f, 180f)
            sb.tvFontSizeLabel.text = "Ukuran Teks: ${layer.textSizePx.toInt()}px"
            sb.sliderFontSize.addOnChangeListener { _, v, _ ->
                layer.textSizePx = v
                layer.textSizeEdited = true
                sb.tvFontSizeLabel.text = "Ukuran Teks: ${v.toInt()}px"
                binding.previewView.refreshSceneEdits()
            }
        }

        fun bindTransform(slider: Slider, label: TextView, prefix: String, suffix: String, initial: Float, apply: (Float) -> Unit) {
            slider.value = initial.coerceIn(slider.valueFrom, slider.valueTo)
            label.text = "$prefix: ${String.format("%.1f", initial)}$suffix"
            slider.addOnChangeListener { _, v, _ ->
                apply(v)
                label.text = "$prefix: ${String.format("%.1f", v)}$suffix"
                binding.previewView.refreshSceneEdits()
            }
        }

        bindTransform(sb.sliderOffsetX, sb.tvOffsetXLabel, "Posisi X", "px", layer.userOffsetX) { layer.userOffsetX = it }
        bindTransform(sb.sliderOffsetY, sb.tvOffsetYLabel, "Posisi Y", "px", layer.userOffsetY) { layer.userOffsetY = it }
        bindTransform(sb.sliderScale, sb.tvScaleLabel, "Scale", "x", layer.userScale) { layer.userScale = it }
        bindTransform(sb.sliderRotation, sb.tvRotationLabel, "Rotation", "°", layer.userRotation) { layer.userRotation = it }
        bindTransform(sb.sliderOpacity, sb.tvOpacityLabel, "Opacity", "", layer.userOpacity) { layer.userOpacity = it }

        sb.btnSheetResetTransform.setOnClickListener {
            layer.userOffsetX = 0f
            layer.userOffsetY = 0f
            layer.userScale = 1f
            layer.userRotation = 0f
            layer.userOpacity = 1f
            sb.sliderOffsetX.value = 0f
            sb.sliderOffsetY.value = 0f
            sb.sliderScale.value = 1f
            sb.sliderRotation.value = 0f
            sb.sliderOpacity.value = 1f
            binding.previewView.refreshSceneEdits()
        }

        sb.effectsContainer.removeAllViews()
        if (layer.effects.isEmpty()) {
            sb.tvEffectsHeader.text = "TIDAK ADA EFEK"
        } else {
            sb.tvEffectsHeader.text = "EFEK LAYER (${layer.effects.size})"
            for (fx in layer.effects) {
                val sw = MaterialSwitch(this).apply {
                    text = fx.label
                    isChecked = fx.enabled
                    setTextColor(getColor(R.color.text_primary))
                    setOnCheckedChangeListener { _, checked ->
                        fx.enabled = checked
                        refreshLayerList()
                        binding.previewView.refreshSceneEdits()
                    }
                }
                sb.effectsContainer.addView(sw)
            }
        }

        sheet.show()
    }

    private fun showExportMenu() {
        val active = scene ?: return
        val options = arrayOf(
            "Video MP4 · 1080p 60fps",
            "Video MP4 · 720p 60fps",
            "Video MP4 · 1080p 30fps",
            "Simpan XML Modifikasi",
        )
        MaterialAlertDialogBuilder(this)
            .setTitle("Export Native")
            .setItems(options) { _, which ->
                if (which == 3) {
                    saveXmlDoc.launch("${active.title.replace(Regex("[^A-Za-z0-9_-]"), "_")}.xml")
                    return@setItems
                }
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
        binding.btnPlay.setImageResource(R.drawable.ic_play)
        syncAudioPlayback(false)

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
                val result = withContext(Dispatchers.IO) {
                    VideoExporter.exportMp4(
                        context = this@MainActivity,
                        scene = active,
                        mediaRepo = binding.previewView.mediaRepo,
                        engineController = binding.previewView.engineController,
                        reqWidth = w,
                        reqHeight = h,
                        fps = fps,
                    ) { p ->
                        val pct = (p * 100f).toInt().coerceIn(0, 100)
                        runOnUiThread {
                            bar.progress = pct
                            dialog.setMessage("$pct%")
                        }
                    }
                }
                dialog.dismiss()
                MaterialAlertDialogBuilder(this@MainActivity)
                    .setTitle("Export Selesai")
                    .setMessage("Video tersimpan di Movies/AMPresetStudio/${result.displayName}")
                    .setPositiveButton("Putar") { _, _ ->
                        runCatching {
                            val playIntent = Intent(Intent.ACTION_VIEW).apply {
                                setDataAndType(result.uri, "video/mp4")
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            startActivity(playIntent)
                        }
                    }
                    .setNegativeButton("Tutup", null)
                    .show()
            } catch (err: Exception) {
                dialog.dismiss()
                MaterialAlertDialogBuilder(this@MainActivity)
                    .setTitle("Export Gagal")
                    .setMessage(err.message ?: "Error tidak diketahui")
                    .setPositiveButton("Tutup", null)
                    .show()
            }
        }
    }

    override fun onPause() {
        super.onPause()
        resumePlay = binding.previewView.playing
        binding.previewView.setPlayingState(false)
        runCatching { mediaPlayer?.pause() }
    }

    override fun onResume() {
        super.onResume()
        if (resumePlay) {
            binding.previewView.setPlayingState(true)
            binding.btnPlay.setImageResource(R.drawable.ic_pause)
            syncAudioPlayback(true)
        }
    }

    override fun onDestroy() {
        runCatching { mediaPlayer?.release() }
        mediaPlayer = null
        binding.previewView.release()
        super.onDestroy()
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private class MediaSlotAdapter(
        private val onReplace: (MediaSlot) -> Unit,
        private val resolveThumb: (MediaSlot) -> android.graphics.Bitmap?,
    ) : RecyclerView.Adapter<MediaSlotAdapter.Holder>() {
        private val items = mutableListOf<MediaSlot>()

        fun submit(list: List<MediaSlot>) {
            items.clear()
            items.addAll(list)
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.item_media_slot, parent, false)
            return Holder(view)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val slot = items[position]
            holder.title.text = slot.label
            holder.sub.text = "Dipakai ${slot.layerIds.size} klip · ${slot.kind}"
            val bmp = resolveThumb(slot)
            if (bmp != null && !bmp.isRecycled) {
                holder.thumb.setImageBitmap(bmp)
            } else {
                holder.thumb.setImageDrawable(null)
            }
            holder.btn.setOnClickListener { onReplace(slot) }
        }

        class Holder(view: View) : RecyclerView.ViewHolder(view) {
            val thumb: ImageView = view.findViewById(R.id.ivSlotThumb)
            val title: TextView = view.findViewById(R.id.tvSlotTitle)
            val sub: TextView = view.findViewById(R.id.tvSlotSub)
            val btn: com.google.android.material.button.MaterialButton = view.findViewById(R.id.btnReplaceSlot)
        }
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
            holder.tag.text = when {
                item.hasLiftEffect() -> "CC/FX"
                item.kind == "image" -> "IMG"
                item.kind == "video" -> "VID"
                item.kind == "text" -> "TXT"
                item.kind == "group" -> "GRP"
                item.kind == "audio" -> "AUD"
                item.kind == "null" -> "NULL"
                else -> "SHP"
            }
            holder.title.text = item.label
            val activeFx = item.effects.count { it.enabled }
            holder.sub.text = String.format("%.1f–%.1fs · %d fx", item.startTimeMs / 1000f, item.endTimeMs / 1000f, activeFx)
            holder.sw.setOnCheckedChangeListener(null)
            holder.sw.isChecked = item.visible
            holder.sw.setOnCheckedChangeListener { _, checked -> onToggle(item, checked) }
            holder.itemView.setOnClickListener { onClick(item) }
        }

        class Holder(view: View) : RecyclerView.ViewHolder(view) {
            val tag: TextView = view.findViewById(R.id.tvKindTag)
            val title: TextView = view.findViewById(R.id.tvLayerTitle)
            val sub: TextView = view.findViewById(R.id.tvLayerSub)
            val sw: MaterialSwitch = view.findViewById(R.id.swVisible)
        }
    }
}
