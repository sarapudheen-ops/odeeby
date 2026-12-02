package com.odeeby.app

import android.app.Application

/**
 * Odeeby application.
 *
 * Private garage tool: no analytics, no cloud, no Play Store. The app is
 * offline-first; the only optional network call is VIN decoding through
 * NHTSA vPIC, added in M4.
 */
class OdeebyApp : Application()
