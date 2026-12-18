package com.freewatchnav.app.service

import com.freewatchnav.app.model.NavRoute
import com.freewatchnav.app.model.NavState
import com.freewatchnav.app.model.TravelProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

object NavSessionRepository {
    private val _navState = MutableStateFlow(NavState())
    val navState: StateFlow<NavState> = _navState.asStateFlow()

    @Volatile
    var isGoogleMapsMirrorEnabled: Boolean = true

    @Volatile
    var isVoiceGuidanceEnabled: Boolean = true

    @Volatile
    var isCallerIdRelayEnabled: Boolean = true

    @Volatile
    var selectedProfile: TravelProfile = TravelProfile.MOTORBIKE

    @Volatile
    var activeRoute: NavRoute? = null

    fun updateState(newState: NavState) {
        _navState.value = newState
    }

    fun clear() {
        activeRoute = null
        _navState.value = NavState()
    }
}
