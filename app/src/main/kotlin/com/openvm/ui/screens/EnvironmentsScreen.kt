package com.openvm.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openvm.ui.theme.TextSecondary

/**
 * Environments tab (I-04) — the container-card grid that used to be the
 * Home screen content. The grid itself (with the trailing dashed
 * "Add environment" tile) is injected by [MainScreen] as [gridContent].
 */
@Composable
fun EnvironmentsScreen(
    modifier: Modifier = Modifier,
    gridContent: @Composable () -> Unit,
    installedCount: Int = 0,
    totalCount: Int = 0
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 16.dp, bottom = 12.dp)
    ) {
        Row(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Environments",
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Default
                )
                Text(
                    text = if (totalCount == 0) {
                        "Nothing installed yet — create one below"
                    } else {
                        "$installedCount of $totalCount installed"
                    },
                    color = TextSecondary,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Default
                )
            }
        }
        Spacer(modifier = Modifier.height(14.dp))
        gridContent()
    }
}
