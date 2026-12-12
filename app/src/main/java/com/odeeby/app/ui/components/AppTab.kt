package com.odeeby.app.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.odeeby.app.ui.theme.Corners
import com.odeeby.app.ui.theme.Odeeby
import com.odeeby.app.ui.theme.OdeebyType

/** The five places the app has. Order is the order of the tab bar. */
enum class AppTab(val label: String, val icon: OdeebyIcon) {
    Adapter("Adapter", OdeebyIcon.Adapter),
    Vehicle("Vehicle", OdeebyIcon.Vehicle),
    SelfTest("Self-test", OdeebyIcon.Checklist),
    Terminal("Terminal", OdeebyIcon.Terminal),
    Database("Database", OdeebyIcon.Database),
}

/**
 * Bottom navigation.
 *
 * All five screens are one tap apart and none of them is a modal, so a tab bar
 * is the honest structure: the mechanic can watch live values, then jump to
 * the terminal, then come back, without losing what the car is doing. Each tab
 * is a selectable element for TalkBack and is never hidden behind a menu.
 */
@Composable
fun AppTabBar(
    current: AppTab,
    onSelect: (AppTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Odeeby.colors
    Column(
        modifier
            .fillMaxWidth()
            .background(c.surface)
            .windowInsetsPadding(WindowInsets.navigationBars),
    ) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.outlineSoft))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup()
                .padding(horizontal = 6.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            AppTab.entries.forEach { tab ->
                TabItem(
                    tab = tab,
                    selected = tab == current,
                    onClick = { onSelect(tab) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun TabItem(
    tab: AppTab,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Odeeby.colors
    val tint by animateColorAsState(
        targetValue = if (selected) c.primary else c.faint,
        label = "tabTint",
    )
    val pill by animateColorAsState(
        targetValue = if (selected) c.primaryContainer else Color.Transparent,
        label = "tabPill",
    )
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(Corners.inner))
            .selectable(
                selected = selected,
                onClick = onClick,
                role = Role.Tab,
            )
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Box(
            Modifier
                .clip(RoundedCornerShape(Corners.pill))
                .background(pill)
                .padding(horizontal = 16.dp, vertical = 5.dp),
            contentAlignment = Alignment.Center,
        ) {
            OdeebyIconView(
                icon = tab.icon,
                tint = tint,
                size = 21.dp,
                strokeWidth = if (selected) 2.1.dp else 1.8.dp,
            )
        }
        Text(
            text = tab.label,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = OdeebyType.micro.copy(fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium),
            color = tint,
        )
    }
}
