package dev.entangle.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import dev.entangle.app.domain.NoticeText

@Composable
internal fun NoticeText.resolve(): String =
    when (this) {
        is NoticeText.Resource ->
            if (args.isEmpty()) {
                stringResource(resId)
            } else {
                stringResource(resId, *args.toTypedArray())
            }
        is NoticeText.Literal -> text
    }
