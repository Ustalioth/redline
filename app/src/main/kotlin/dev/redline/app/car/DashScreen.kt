package dev.redline.app.car

import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.NavigationTemplate

/**
 * Écran unique : `NavigationTemplate` dont la surface est entièrement dessinée par
 * [DashSession]. La barre d'actions est imposée par le template ; on y met une seule action.
 */
class DashScreen(carContext: CarContext, private val onResetPeaks: () -> Unit) : Screen(carContext) {

    override fun onGetTemplate(): Template {
        val resetPeaks = Action.Builder()
            .setTitle("Pics ↺")
            .setOnClickListener {
                onResetPeaks()
                CarToast.makeText(carContext, "Repères de pic remis à zéro", CarToast.LENGTH_SHORT).show()
            }
            .build()
        return NavigationTemplate.Builder()
            .setActionStrip(ActionStrip.Builder().addAction(resetPeaks).build())
            .build()
    }
}
