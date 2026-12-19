package app.pdfeditor

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import kotlinx.coroutines.CompletableDeferred

class PdfApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppCtx.app = this
        PDFBoxResourceLoader.init(this)
    }
}

object AppCtx {
    lateinit var app: Application
    var activity: MainActivity? = null
    /** PDF opened from outside the app (file manager, "Open with"). */
    var pendingOpen: Uri? = null
}

class MainActivity : ComponentActivity() {
    private var pending: CompletableDeferred<Uri?>? = null
    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { pending?.complete(it) }

    suspend fun pick(mimes: Array<String>): Uri? {
        val d = CompletableDeferred<Uri?>(); pending = d
        picker.launch(mimes)
        return d.await()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppCtx.activity = this
        if (intent?.action == Intent.ACTION_VIEW) AppCtx.pendingOpen = intent.data
        setContent {
            App(onReady = { st ->
                AppCtx.pendingOpen?.let { u -> AppCtx.pendingOpen = null; readUri(u)?.let { f -> st.openFile(f.bytes, f.name) } }
            })
        }
    }

    override fun onDestroy() { if (AppCtx.activity === this) AppCtx.activity = null; super.onDestroy() }
}
