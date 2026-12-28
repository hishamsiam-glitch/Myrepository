package com.hishamsiam.appguard

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/** Launcher entry: routes to the parent or child screen depending on the build flavor. */
class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val next = if (Store.get(this).role == Role.PARENT) ParentMainActivity::class.java else ChildMainActivity::class.java
        startActivity(Intent(this, next).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        finish()
    }
}
