package kone.app.di

import android.content.Context
import kone.core.metro.metroGraph

val Context.appGraph get() = metroGraph<AppGraph>()
