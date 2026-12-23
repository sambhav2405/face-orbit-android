package com.facesorter.app

import android.content.ContentProvider
import android.content.ContentValues
import android.content.UriMatcher
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileNotFoundException

/**
 * Read-only link for Sambhav Gallery. Protected by the signature-level permission
 * com.sambhavjain.faceorbit.permission.READ_PEOPLE, so only an app signed with the same key can read it.
 * Shares only: person id, name, photo count, photo keys ("m:<mediaId>") and the face thumbnail. Nothing goes online.
 */
class PeopleProvider : ContentProvider() {
    private val matcher = UriMatcher(UriMatcher.NO_MATCH).apply {
        addURI(AUTH, "people", 1); addURI(AUTH, "links", 4); addURI(AUTH, "people/*/photos", 2); addURI(AUTH, "people/*/thumb", 3)
    }

    override fun onCreate() = true
    private var store: PeopleStore? = null
    private var stamp = 0L
    @Synchronized private fun cached(c: android.content.Context): PeopleStore {
        val t = FaceModel.file(c, "people.json").let { it.lastModified() + it.path.length }
        val s = store
        if (s != null && t == stamp) return s
        return PeopleStore(c).also { store = it; stamp = t }
    }

    private fun guard() {
        val c = context ?: throw SecurityException()
        if (c.checkPermission(PERM, Binder.getCallingPid(), Binder.getCallingUid()) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            throw SecurityException("READ_PEOPLE permission required")
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? {
        guard()
        val store = cached(context!!)
        return when (matcher.match(uri)) {
            1 -> MatrixCursor(arrayOf("id", "name", "count")).also { c ->
                for (p in store.people) c.addRow(arrayOf(p.id, p.name, (p.matches + p.added - p.removed).size))
            }
            2 -> {
                val p = store.people.find { it.id == uri.pathSegments[1] }
                MatrixCursor(arrayOf("key")).also { c -> if (p != null) for (k in (p.matches + p.added) - p.removed) c.addRow(arrayOf(k)) }
            }
            4 -> MatrixCursor(arrayOf("id", "key")).also { c ->
                for (p in store.people) for (k in (p.matches + p.added) - p.removed) c.addRow(arrayOf(p.id, k))
            }
            else -> null
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        guard()
        if (matcher.match(uri) != 3 || mode != "r") throw FileNotFoundException()
        val p = PeopleStore(context!!).people.find { it.id == uri.pathSegments[1] } ?: throw FileNotFoundException()
        val f = File(p.thumb)
        if (!f.exists() || f.parentFile?.canonicalPath != context!!.filesDir.canonicalPath) throw FileNotFoundException()
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()

    companion object {
        const val AUTH = BuildConfig.APPLICATION_ID + ".people"
        const val PERM = BuildConfig.APPLICATION_ID + ".permission.READ_PEOPLE"
    }
}
