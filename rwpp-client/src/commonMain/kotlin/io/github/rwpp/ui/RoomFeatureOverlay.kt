package io.github.rwpp.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.rwpp.api.game.mode.RoomFeatureSession
import io.github.rwpp.widget.v2.AeroButton
import io.github.rwpp.widget.v2.AeroHeader
import io.github.rwpp.widget.v2.AeroPanel

@Composable
internal fun RoomFeatureOverlay(session: RoomFeatureSession) {
    val boards by session.boards.collectAsState()
    if (boards.isEmpty()) return
    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier.align(Alignment.TopCenter).padding(top = 44.dp).widthIn(max = 300.dp)
                .heightIn(max = 250.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            for ((id, board) in boards) key(id) {
                AeroPanel {
                    Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        AeroHeader(board.title)
                        if (board.notice.isNotEmpty()) Text(board.notice, style = MaterialTheme.typography.bodySmall)
                        for (row in board.rows) {
                            Text(row.label + "  " + row.value, style = MaterialTheme.typography.bodySmall)
                        }
                        for (action in board.actions) key(action.id) {
                            AeroButton(text = action.label, onClick = { session.requestAction(id, action.id) })
                        }
                    }
                }
            }
        }
    }
}
