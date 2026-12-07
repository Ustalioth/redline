package dev.redline.app.car

import android.content.pm.ApplicationInfo
import androidx.car.app.CarAppService
import androidx.car.app.Session
import androidx.car.app.validation.HostValidator

/**
 * Point d'entrée Android Auto. Déclaré en catégorie NAVIGATION dans le manifeste : c'est ce
 * qui donne accès à la surface de dessin libre.
 */
class DashCarAppService : CarAppService() {

    override fun createHostValidator(): HostValidator =
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            // Debug : accepte aussi le Desktop Head Unit et les hôtes de test.
            HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
        } else {
            // Release : uniquement les hôtes Android Auto signés par Google (liste fournie par la bibliothèque).
            HostValidator.Builder(applicationContext)
                .addAllowedHosts(androidx.car.app.R.array.hosts_allowlist_sample)
                .build()
        }

    override fun onCreateSession(): Session = DashSession()
}
