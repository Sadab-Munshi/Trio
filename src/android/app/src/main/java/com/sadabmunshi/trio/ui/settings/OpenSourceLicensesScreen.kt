package com.sadabmunshi.trio.ui.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.sadabmunshi.trio.R
import com.sadabmunshi.trio.ui.markdown.MarkdownText

/** Shows the checked-in project and third-party notices copied into APK assets. */
@Composable
fun OpenSourceLicensesScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val thirdPartyNotices = remember(context) {
        context.assets.open("open-source-licenses/THIRD_PARTY_LICENSES.md")
            .bufferedReader()
            .use { it.readText() }
    }
    val projectLicense = remember(context) {
        context.assets.open("open-source-licenses/LICENSE")
            .bufferedReader()
            .use { it.readText() }
    }

    SettingsScaffold(
        title = stringResource(R.string.about_open_source_licenses),
        onBack = onBack,
    ) {
        SettingsSection(header = stringResource(R.string.open_source_third_party_heading)) {
            MarkdownText(
                markdown = thirdPartyNotices,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        SettingsSection(header = stringResource(R.string.open_source_project_license_heading)) {
            MarkdownText(
                markdown = projectLicense,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}
