package com.example.mediastoregson.data

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import com.example.mediastoregson.helper.Config
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException

data class ExportResult(
    val count: Int,
    val bytesWritten: Int
)

interface UserDataSource {
    fun saveUsers(users: List<User>): Result<Unit>
    fun loadUsers(): Result<MutableList<User>>
    fun exportToUri(uri: Uri, users: List<User>): Result<ExportResult>
    fun importFromUri(uri: Uri): Result<MutableList<User>>
}

class UserRepository(private val context: Context) : UserDataSource {

    override fun saveUsers(users: List<User>): Result<Unit> {
        val json = UserJsonCodec.toJson(users)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            saveUsersMediaStore(json)
        } else {
            saveUsersLegacy(json)
        }
    }

    override fun loadUsers(): Result<MutableList<User>> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            loadUsersMediaStore()
        } else {
            loadUsersLegacy()
        }
    }

    fun getFileUri(): Uri? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            val file = getLegacyFile()
            return if (file.exists()) Uri.fromFile(file) else null
        }
        return queryMediaStoreUris().firstOrNull()
    }

    override fun exportToUri(uri: Uri, users: List<User>): Result<ExportResult> {
        val bytes = UserJsonCodec.toJson(users).toByteArray(Charsets.UTF_8)
        return try {
            writeBytesWithFallback(
                uri = uri,
                bytes = bytes,
                modes = listOf("wt", "rwt", "w")
            )
            Result.success(ExportResult(count = users.size, bytesWritten = bytes.size))
        } catch (e: Exception) {
            runCatching {
                if (DocumentsContract.isDocumentUri(context, uri)) {
                    DocumentsContract.deleteDocument(context.contentResolver, uri)
                }
            }
            Result.failure(IOException("Gagal export file: ${e.message ?: "tidak dapat menulis"}", e))
        }
    }

    override fun importFromUri(uri: Uri): Result<MutableList<User>> {
        return try {
            val inputStream = context.contentResolver.openInputStream(uri)
                ?: return Result.failure(IOException("Tidak dapat membuka file yang dipilih"))

            val json = inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            if (json.isEmpty()) {
                return Result.failure(
                    IllegalArgumentException("File yang dipilih kosong (0 byte). Pastikan file JSON sudah berisi data.")
                )
            }
            UserJsonCodec.fromJson(json)
        } catch (e: SecurityException) {
            Result.failure(IOException("Izin akses file ditolak: ${e.message ?: "izin diperlukan"}", e))
        } catch (e: Exception) {
            Result.failure(IOException("Gagal membaca file import: ${e.message ?: "error"}", e))
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun saveUsersMediaStore(json: String): Result<Unit> {
        val resolver = context.contentResolver
        val bytes = json.toByteArray(Charsets.UTF_8)

        for (existingUri in queryMediaStoreUris()) {
            try {
                writeBytesWithFallback(
                    uri = existingUri,
                    bytes = bytes,
                    modes = listOf("rwt", "wt", "w")
                )
                return Result.success(Unit)
            } catch (_: FileNotFoundException) {
                // Physical file was removed externally; clean up stale MediaStore row.
                runCatching { resolver.delete(existingUri, null, null) }
            } catch (_: SecurityException) {
                // Row belongs to a different installation; fall through to create a new owned entry.
            } catch (e: Exception) {
                return Result.failure(IOException("Gagal menyimpan ke MediaStore: ${e.message}", e))
            }
        }

        val collectionUri = MediaStore.Files.getContentUri(Config.VOLUME_NAME)
        val contentValues = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, Config.FILE_NAME)
            put(MediaStore.MediaColumns.MIME_TYPE, Config.MIME_TYPE)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Config.RELATIVE_PATH)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }

        val insertedUri = try {
            resolver.insert(collectionUri, contentValues)
        } catch (e: Exception) {
            return Result.failure(IOException("Gagal membuat file di MediaStore: ${e.message}", e))
        } ?: return Result.failure(IOException("MediaStore tidak mengembalikan URI baru"))

        return try {
            writeBytesWithFallback(
                uri = insertedUri,
                bytes = bytes,
                modes = listOf("wt", "rwt", "w")
            )
            val publishValues = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }
            resolver.update(insertedUri, publishValues, null, null)
            Result.success(Unit)
        } catch (e: Exception) {
            runCatching { resolver.delete(insertedUri, null, null) }
            Result.failure(IOException("Gagal menulis data ke MediaStore: ${e.message}", e))
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun loadUsersMediaStore(): Result<MutableList<User>> {
        val resolver = context.contentResolver
        val candidateUris = queryMediaStoreUris()
        if (candidateUris.isEmpty()) {
            return Result.success(mutableListOf())
        }

        for (uri in candidateUris) {
            try {
                val inputStream = resolver.openInputStream(uri) ?: continue
                val json = inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                if (json.isBlank()) {
                    return Result.success(mutableListOf())
                }
                return UserJsonCodec.fromJson(json)
            } catch (_: FileNotFoundException) {
                runCatching { resolver.delete(uri, null, null) }
            } catch (_: SecurityException) {
                // Ignore files owned by a previous install that we cannot read under scoped storage.
            } catch (e: Exception) {
                return Result.failure(IOException("Gagal membaca data dari MediaStore: ${e.message}", e))
            }
        }

        return Result.success(mutableListOf())
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun queryMediaStoreUris(): List<Uri> {
        val resolver = context.contentResolver
        val queryUri = MediaStore.Files.getContentUri(Config.VOLUME_NAME)
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.OWNER_PACKAGE_NAME
        )
        val selection =
            "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.RELATIVE_PATH}=?"
        val selectionArgs = arrayOf(Config.FILE_NAME, Config.RELATIVE_PATH)
        val sortOrder = "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"

        val ownedUris = mutableListOf<Uri>()
        val otherUris = mutableListOf<Uri>()

        resolver.query(queryUri, projection, selection, selectionArgs, sortOrder)?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
            val ownerCol = cursor.getColumnIndex(MediaStore.MediaColumns.OWNER_PACKAGE_NAME)
            while (cursor.moveToNext()) {
                val id = cursor.getLong(idCol)
                val uri = Uri.withAppendedPath(queryUri, id.toString())
                val owner = if (ownerCol >= 0) cursor.getString(ownerCol) else null
                if (owner == context.packageName) {
                    ownedUris.add(uri)
                } else {
                    otherUris.add(uri)
                }
            }
        }

        return ownedUris + otherUris
    }

    @Suppress("DEPRECATION")
    private fun getLegacyFile(): File {
        val docsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
        return File(File(docsDir, "MyApp"), Config.FILE_NAME)
    }

    private fun saveUsersLegacy(json: String): Result<Unit> {
        return try {
            val file = getLegacyFile()
            file.parentFile?.let { parent ->
                if (!parent.exists() && !parent.mkdirs()) {
                    return Result.failure(IOException("Gagal membuat folder ${parent.absolutePath}"))
                }
            }
            file.writeText(json, Charsets.UTF_8)
            MediaScannerConnection.scanFile(
                context,
                arrayOf(file.absolutePath),
                arrayOf(Config.MIME_TYPE),
                null
            )
            Result.success(Unit)
        } catch (e: SecurityException) {
            Result.failure(IOException("Izin penyimpanan eksternal diperlukan untuk menyimpan data", e))
        } catch (e: Exception) {
            Result.failure(IOException("Gagal menyimpan file: ${e.message}", e))
        }
    }

    private fun loadUsersLegacy(): Result<MutableList<User>> {
        return try {
            val file = getLegacyFile()
            if (!file.exists()) {
                return Result.success(mutableListOf())
            }
            val json = file.readText(Charsets.UTF_8)
            if (json.isBlank()) {
                return Result.success(mutableListOf())
            }
            UserJsonCodec.fromJson(json)
        } catch (e: SecurityException) {
            Result.failure(IOException("Izin penyimpanan eksternal diperlukan untuk membaca data", e))
        } catch (e: Exception) {
            Result.failure(IOException("Gagal membaca file: ${e.message}", e))
        }
    }

    /**
     * Writes [bytes] to [uri] trying multiple access modes because OEM DocumentProviders
     * (such as Xiaomi DownloadsProvider) may reject "wt"/"rwt" while supporting "w" or PFD writes.
     */
    private fun writeBytesWithFallback(uri: Uri, bytes: ByteArray, modes: List<String>) {
        val resolver = context.contentResolver
        var lastError: Exception? = null

        for (mode in modes) {
            try {
                val stream = resolver.openOutputStream(uri, mode)
                if (stream != null) {
                    stream.use { out ->
                        out.write(bytes)
                        out.flush()
                    }
                    return
                }
            } catch (e: Exception) {
                lastError = e
            }
        }

        // Fallback via ParcelFileDescriptor with explicit truncate for providers supporting "w" only.
        try {
            val pfd = resolver.openFileDescriptor(uri, "w")
            if (pfd != null) {
                ParcelFileDescriptor.AutoCloseOutputStream(pfd).use { fos ->
                    runCatching { (fos as FileOutputStream).channel.truncate(0) }
                    fos.write(bytes)
                    fos.flush()
                }
                return
            }
        } catch (e: Exception) {
            lastError = e
        }

        // Final fallback using default ContentResolver.openOutputStream(uri).
        try {
            val stream = resolver.openOutputStream(uri)
            if (stream != null) {
                stream.use { out ->
                    out.write(bytes)
                    out.flush()
                }
                return
            }
        } catch (e: Exception) {
            lastError = e
        }

        throw lastError ?: IOException("Tidak dapat membuka output stream untuk $uri")
    }
}
