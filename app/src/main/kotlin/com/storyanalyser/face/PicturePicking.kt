package com.storyanalyser.face

import android.content.Context
import android.net.Uri
import com.storyanalyser.StoryApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Copies a picture the user picked (gallery or files) into app storage and makes it the character's picture. */
suspend fun useOwnPicture(app: StoryApp, context: Context, gameId: Long, key: String, uri: Uri) {
    val f = withContext(Dispatchers.IO) {
        val dir = File(context.filesDir, "avatars").apply { mkdirs() }
        File(dir, "${gameId}_${key.hashCode()}_${System.currentTimeMillis()}.img").also { out ->
            context.contentResolver.openInputStream(uri)?.use { i -> out.outputStream().use { i.copyTo(it) } }
        }
    }
    app.repository.setCustomAvatar(gameId, key, f.path)
}

/** "No picture": the character keeps its initials and is no longer suggested by the face finder. */
suspend fun useNoPicture(app: StoryApp, gameId: Long, key: String) =
    app.repository.setCustomAvatar(gameId, key, com.storyanalyser.data.db.CharacterEntity.NO_PICTURE)
