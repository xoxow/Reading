package io.github.xoxow.reading

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.artifex.mupdf.fitz.Document
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * M0 확인용 화면.
 * - 앱이 설치되어 열리는지(빌드·서명 확인)
 * - MuPDF 네이티브 라이브러리가 폰에서 실제로 동작하는지(PDF 열기 → 쪽수와 첫 쪽 글자 추출)
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val colors = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()
            MaterialTheme(colorScheme = colors) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    M0Screen()
                }
            }
        }
    }
}

@Composable
private fun M0Screen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var result by remember { mutableStateOf("PDF를 골라 MuPDF가 동작하는지 확인하세요.") }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        result = "분석 중…"
        scope.launch {
            result = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                    inspectPdf(bytes)
                }.getOrElse { e -> "오류: ${e::class.simpleName}: ${e.message}" }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp)
            .verticalScroll(rememberScrollState())
    ) {
        Text("원서 리더", style = MaterialTheme.typography.headlineMedium)
        Text(
            "버전 ${BuildConfigInfo.versionName(context)} · M0",
            style = MaterialTheme.typography.bodyMedium
        )
        Spacer(Modifier.height(24.dp))
        Button(onClick = { picker.launch(arrayOf("application/pdf")) }) {
            Text("PDF 열어 보기")
        }
        Spacer(Modifier.height(24.dp))
        Text(result, style = MaterialTheme.typography.bodyLarge)
    }
}

/** MuPDF로 PDF를 열어 쪽수, 첫 쪽의 글자 수와 앞부분을 돌려준다. */
private fun inspectPdf(bytes: ByteArray): String {
    val doc = Document.openDocument(bytes, "application/pdf")
    try {
        val pageCount = doc.countPages()
        val page = doc.loadPage(0)
        val text = StringBuilder()
        var blockCount = 0
        try {
            val stext = page.toStructuredText()
            val blocks = stext.blocks
            blockCount = blocks.size
            for (block in blocks) {
                for (line in block.lines) {
                    for (ch in line.chars) text.appendCodePoint(ch.c)
                    text.append('\n')
                }
                text.append('\n')
            }
            stext.destroy()
        } finally {
            page.destroy()
        }
        val hasText = text.isNotBlank()
        return buildString {
            appendLine("MuPDF 동작 확인 ✓")
            appendLine("쪽수: ${pageCount}")
            appendLine("첫 쪽 글자 블록: ${blockCount}개, 글자 ${text.length}자")
            appendLine(
                if (hasText) "텍스트 레이어 있음 ✓" else "텍스트 레이어 없음 (OCR 안 된 스캔본일 수 있음)"
            )
            if (hasText) {
                appendLine()
                appendLine("── 첫 쪽 앞부분 ──")
                append(text.take(1500))
            }
        }
    } finally {
        doc.destroy()
    }
}

private object BuildConfigInfo {
    fun versionName(context: android.content.Context): String =
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "?"
}
