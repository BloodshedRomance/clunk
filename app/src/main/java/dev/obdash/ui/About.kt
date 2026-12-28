package dev.obdash.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.sp

private const val PRIVACY = "https://github.com/BloodshedRomance/clunk/blob/main/PRIVACY.md"

@Composable internal fun AboutCard(licenses: () -> Unit) {
    val c = LocalContext.current; val version = remember { c.packageManager.getPackageInfo(c.packageName, 0).versionName }
    Card { Text("CLUNK $version", color = Ink); Text("Free and open source, with no warranty.", color = Ink2, fontSize = 13.sp)
        Row { TextButton({ try { c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(PRIVACY))) } catch (e: ActivityNotFoundException) {} }) { Text("Privacy policy") }; TextButton(licenses) { Text("Licenses") } } }
}

@Composable internal fun LicensesScreen(back: () -> Unit) {
    val c = LocalContext.current; val parts = remember { c.assets.open("licenses.txt").bufferedReader().use { it.readText() }.split("\n\n") }
    Titled("Licenses", back) { LazyColumn { items(parts) { Text(it + "\n", color = Ink2, fontSize = 13.sp) } } }
}
