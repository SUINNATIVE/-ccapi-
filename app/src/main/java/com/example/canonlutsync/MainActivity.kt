package com.example.canonlutsync

import android.Manifest
import android.content.pm.PackageManager
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import java.io.File

class MainActivity : ComponentActivity() {
    private lateinit var wifiBinder: WifiNetworkBinder
    private var cameraIp = "192.168.1.2"
    private var ccapiClient: CanonCcapiClient? = null
    private var currentPhotoFile: File? = null
    private var glView: GLSurfaceView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        wifiBinder = WifiNetworkBinder(this) { cameraIp }.apply { bindToWifi() }

        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            registerForActivityResult(ActivityResultContracts.RequestPermission()) {}.launch(
                Manifest.permission.WRITE_EXTERNAL_STORAGE,
            )
        }

        setContent {
            var ip by remember { mutableStateOf(cameraIp) }
            var port by remember { mutableStateOf("8080") }
            var user by remember { mutableStateOf("") }
            var pass by remember { mutableStateOf("") }
            var status by remember { mutableStateOf("热点模式：手机先连相机 Wi-Fi，填相机屏幕显示的 IP（通常 192.168.1.2）；路由器模式：与相机连同一 Wi-Fi") }
            var lutIntensity by remember { mutableFloatStateOf(0.85f) }
            var exposure by remember { mutableFloatStateOf(0f) }
            var contrast by remember { mutableFloatStateOf(1f) }
            var saturation by remember { mutableFloatStateOf(1f) }
            var smoothSkin by remember { mutableFloatStateOf(0f) }

            val renderer = remember {
                LutRenderer(this@MainActivity) { exportedBitmap ->
                    val name = "LUT_${System.currentTimeMillis()}.jpg"
                    val uri = GalleryExporter.saveBitmapWithExif(this@MainActivity, exportedBitmap, currentPhotoFile, name)
                    exportedBitmap.recycle()
                    runOnUiThread {
                        Toast.makeText(
                            this@MainActivity,
                            if (uri != null) "已导出到相册: $name" else "导出失败",
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
            }

            val lutPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
                uri ?: return@rememberLauncherForActivityResult
                try {
                    contentResolver.openInputStream(uri)?.use { stream ->
                        val lut = CubeLutParser.parse(stream)
                        renderer.setLut(lut)
                        glView?.requestRender()
                        status = "已加载 LUT (${lut.size}³)"
                    }
                } catch (e: Exception) {
                    status = "LUT 解析失败：${e.message}"
                }
            }

            Column(modifier = Modifier.fillMaxSize().padding(12.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = ip,
                        onValueChange = {
                            ip = it
                            cameraIp = it.trim()
                        },
                        label = { Text("相机 IP") },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                    )
                    Button(onClick = {
                        ccapiClient?.stop()
                        wifiBinder.rebind()
                        val client = CanonCcapiClient(
                            ip.trim(),
                            port.trim().toIntOrNull() ?: 8080,
                            user.trim(),
                            pass.trim(),
                        )
                        ccapiClient = client
                        lifecycleScope.launch {
                            status = "连接中..."
                            val ok = client.connectAndDiscover()
                            if (ok) {
                                status = "已连接（${ip.trim()}:${port.trim()}），等待拍照..."
                                client.startSyncLoop(
                                    scope = lifecycleScope,
                                    downloadDir = File(cacheDir, "ccapi_photos"),
                                    preferDisplayPreview = true,
                                    onStatus = { status = it },
                                    onNewPhotoSynced = { file ->
                                        currentPhotoFile = file
                                        renderer.setPhoto(file)
                                        glView?.requestRender()
                                        status = "已同步: ${file.name}"
                                    },
                                )
                            } else {
                                status = client.lastError ?: "连接失败，检查 CCAPI 与 Wi-Fi"
                            }
                        }
                    }) { Text("连接") }
                }

                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = port, onValueChange = { port = it }, label = { Text("端口") }, modifier = Modifier.weight(1f), singleLine = true)
                    OutlinedTextField(value = user, onValueChange = { user = it }, label = { Text("账号(可选)") }, modifier = Modifier.weight(1f), singleLine = true)
                    OutlinedTextField(value = pass, onValueChange = { pass = it }, label = { Text("密码(可选)") }, modifier = Modifier.weight(1f), singleLine = true)
                }

                Text("状态：$status", modifier = Modifier.padding(vertical = 4.dp))

                AndroidView(
                    factory = { ctx ->
                        GLSurfaceView(ctx).apply {
                            setEGLContextClientVersion(3)
                            setRenderer(renderer)
                            renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
                            glView = this
                        }
                    },
                    modifier = Modifier.fillMaxWidth().weight(1f),
                )

                Spacer(Modifier.height(6.dp))
                SliderRow("LUT 强度", lutIntensity, 0f..1f) { lutIntensity = it; renderer.lutIntensity = it; glView?.requestRender() }
                SliderRow("曝光", exposure, -2f..2f) { exposure = it; renderer.exposure = it; glView?.requestRender() }
                SliderRow("对比度", contrast, 0.5f..1.5f) { contrast = it; renderer.contrast = it; glView?.requestRender() }
                SliderRow("饱和度", saturation, 0f..2f) { saturation = it; renderer.saturation = it; glView?.requestRender() }
                SliderRow("磨皮", smoothSkin, 0f..1f) { smoothSkin = it; renderer.smoothSkin = it; glView?.requestRender() }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(onClick = { lutPicker.launch("*/*") }, modifier = Modifier.weight(1f)) { Text("导入 .cube") }
                    Button(onClick = { renderer.requestExport(); glView?.requestRender() }, modifier = Modifier.weight(1f)) { Text("导出成片") }
                }
            }
        }
    }

    override fun onDestroy() {
        ccapiClient?.stop()
        wifiBinder.unbind()
        glView = null
        super.onDestroy()
    }
}

@Composable
private fun SliderRow(label: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("$label: ${"%.2f".format(value)}", modifier = Modifier.width(105.dp))
        Slider(value = value, onValueChange = onChange, valueRange = range)
    }
}
