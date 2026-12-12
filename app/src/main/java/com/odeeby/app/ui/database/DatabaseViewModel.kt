package com.odeeby.app.ui.database

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.odeeby.app.OdeebyApp

/** Keep browse, lookup and pending edit state together across screen changes. */
class DatabaseViewModel(application: Application) : AndroidViewModel(application) {
    val controller = DatabaseController((application as OdeebyApp).vehicleCatalog, viewModelScope)
}
