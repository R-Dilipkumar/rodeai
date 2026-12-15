package io.github.rdilipkumar.companion.ui.panel

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.rdilipkumar.companion.agent.ApprovalRequest
import io.github.rdilipkumar.companion.agent.Countdown
import io.github.rdilipkumar.companion.ui.harness

@Composable
private fun OverlayCard(content: @Composable () -> Unit) {
  Surface(Modifier.fillMaxWidth().padding(12.dp), shape = RoundedCornerShape(24.dp), color = harness.surface, shadowElevation = 8.dp) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) { content() }
  }
}

@Composable
fun CountdownCard(countdown: Countdown, onCancel: () -> Unit) = OverlayCard {
  Row(verticalAlignment = Alignment.CenterVertically) {
    Text("${countdown.what} in ${countdown.secondsLeft}…", Modifier.weight(1f), fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = harness.ink)
    Button(onClick = onCancel, modifier = Modifier.heightIn(min = 48.dp)) { Text("Cancel") }
  }
}

@Composable
fun ChoiceCard(request: ApprovalRequest, onPick: (Int?) -> Unit) = OverlayCard {
  Text(request.question, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = harness.ink)
  Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    request.options.forEachIndexed { index, option ->
      Button(onClick = { onPick(index) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(option) }
    }
    OutlinedButton(onClick = { onPick(null) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("None of these") }
  }
}

/** Always on screen while recording; a tap stops it, a drag moves it out of the way. */
@Composable
fun StopRecordingPill(onStop: () -> Unit, onMove: (yPx: Float) -> Unit) {
  Surface(
    modifier = Modifier.padding(8.dp).clip(CircleShape)
      .pointerInput(Unit) {
        detectDragGestures { change, amount ->
          change.consume()
          onMove(amount.y)
        }
      }
      .clickable(onClickLabel = "Stop recording", onClick = onStop),
    shape = CircleShape,
    color = harness.surface,
    shadowElevation = 6.dp,
  ) {
    Row(
      Modifier.heightIn(min = 48.dp).padding(horizontal = 16.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Box(Modifier.size(12.dp).background(harness.heavy, CircleShape))
      Text("Recording · Stop", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = harness.ink)
    }
  }
}
