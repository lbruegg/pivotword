package io.github.lbruegg.pivotword

import android.content.Context
import android.content.SharedPreferences

private const val KEY_APPS = "apps"

fun readerPrefs(context: Context): SharedPreferences =
    context.getSharedPreferences("reader", Context.MODE_PRIVATE)

/** Package names of the apps in which the bubble may appear and text may be read. */
var SharedPreferences.readableApps: Set<String>
    get() = getStringSet(KEY_APPS, null).orEmpty().toSet()
    set(value) = edit().putStringSet(KEY_APPS, value).apply()
