package com.openvm.ui.sheets

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openvm.ui.theme.Amber
import com.openvm.ui.theme.DisplayFamily
import com.openvm.ui.theme.MonoFamily
import com.openvm.ui.theme.TextSecondary
import com.openvm.ui.theme.TextWhite
import com.openvm.ui.utils.performClickHaptic

/**
 * Wizard step 2 — VARIANT.
 *
 * Catalog (release) mode: one chip per manifest `desktop` entry for the
 * selected distro (Minimal / XFCE / MATE / …), each labeled with its real
 * download size. Variants that are not in the manifest render disabled.
 * Legacy package-install mode keeps the old DE/WM card grid.
 */
@Composable
internal fun VariantStepContent(
    variants: List<VariantOption>,
    selectedVariant: String,
    onVariantSelected: (String) -> Unit,
    catalogLoading: Boolean,
    distroColor: androidx.compose.ui.graphics.Color
) {
    val view = LocalView.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
    ) {
        Text(
            text = "VARIANT",
            color = TextSecondary,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = MonoFamily,
            letterSpacing = 0.5.sp,
            modifier = Modifier.padding(bottom = 4.dp)
        )
        Text(
            text = "Minimal = terminal only. Desktop variants include a graphical session.",
            color = TextSecondary,
            fontSize = 11.sp,
            fontFamily = FontFamily.Default,
            modifier = Modifier.padding(bottom = 14.dp)
        )

        if (catalogLoading) {
            Text(
                text = "Checking published variants…",
                color = TextSecondary,
                fontSize = 12.sp,
                fontFamily = FontFamily.Default,
                modifier = Modifier.padding(bottom = 12.dp)
            )
        }

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            variants.forEach { variant ->
                val selected = variant.id == selectedVariant
                val strokeColor = when {
                    selected -> distroColor
                    variant.available -> MaterialTheme.colorScheme.outline
                    else -> MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)
                }
                Card(
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = if (selected) {
                            MaterialTheme.colorScheme.surfaceVariant
                        } else {
                            MaterialTheme.colorScheme.surface
                        }
                    ),
                    border = BorderStroke(if (selected) 2.dp else 1.dp, strokeColor),
                    modifier = Modifier
                        .fillMaxWidth()
                        .alpha(if (variant.available) 1f else 0.55f)
                        .clickable(enabled = variant.available) {
                            view.performClickHaptic()
                            onVariantSelected(variant.id)
                        }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = variant.label,
                                    color = if (selected) {
                                        distroColor
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = DisplayFamily
                                )
                                if (variant.recommended) {
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "RECOMMENDED",
                                        color = TextWhite,
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = MonoFamily,
                                        letterSpacing = 0.2.sp,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(3.dp))
                                            .background(Amber.copy(alpha = 0.9f))
                                            .padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                            Text(
                                text = variant.desc,
                                color = TextSecondary,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Default,
                                modifier = Modifier.padding(top = 2.dp)
                            )
                        }
                        Text(
                            text = variant.sizeLabel ?: if (variant.available) {
                                "Size varies"
                            } else {
                                "Not published yet"
                            },
                            color = if (variant.sizeLabel != null) {
                                if (selected) distroColor else MaterialTheme.colorScheme.onSurfaceVariant
                            } else {
                                TextSecondary
                            },
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = MonoFamily
                        )
                    }
                }
            }
        }

        Text(
            text = "Only variants published in the image catalog can be installed. " +
                "Sizes come straight from the catalog manifest.",
            color = TextSecondary,
            fontSize = 10.sp,
            fontFamily = FontFamily.Default,
            modifier = Modifier.padding(top = 14.dp)
        )
    }
}
