package com.lokalapps.sdk.calling.demo.ui.components

import com.lokalapps.sdk.calling.demo.backend.SetupGuide
import com.lokalapps.sdk.calling.demo.ui.theme.*

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** A provider this build can't use yet: why, the steps to set it up, and the lines to add, ready to copy. */
@Composable
internal fun SetupGuideCard(providerName: String, problem: String, guide: SetupGuide) {
    DemoCard(border = DemoColors.Red) {
        Text("Set up $providerName", color = DemoColors.Ink, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Text(problem, Modifier.padding(top = 4.dp), color = DemoColors.Red, fontSize = 13.sp)
        guide.steps.forEachIndexed { index, step ->
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${index + 1}.", color = DemoColors.Blue, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                Text(step, color = DemoColors.Ink, fontSize = 13.sp, modifier = Modifier.weight(1f))
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(guide.file, Modifier.weight(1f), color = DemoColors.Muted, fontSize = 12.sp)
            CopyAction { guide.snippet }
        }
        Text(guide.snippet, Modifier.fillMaxWidth().padding(top = 4.dp).background(DemoColors.BlueSoft, RoundedCornerShape(10.dp)).padding(12.dp),
            color = DemoColors.Ink, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
    }
}
