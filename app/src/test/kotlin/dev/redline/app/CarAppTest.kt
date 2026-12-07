package dev.redline.app

import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.testing.SessionController
import androidx.car.app.testing.TestAppManager
import androidx.car.app.testing.TestCarContext
import androidx.car.app.testing.TestScreenManager
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import dev.redline.app.car.DashCarAppService
import dev.redline.app.car.DashSession
import dev.redline.render.Box
import dev.redline.render.DashTheme
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CarAppTest {

    private val app = ApplicationProvider.getApplicationContext<RedlineApp>()

    private fun startSession(): Pair<DashSession, TestCarContext> {
        val carContext = TestCarContext.createCarContext(app)
        val session = DashSession()
        SessionController(session, carContext, Intent()).moveToState(Lifecycle.State.RESUMED)
        return session to carContext
    }

    @Test fun `service declare comme app de navigation`() {
        val intent = Intent("androidx.car.app.CarAppService").addCategory("androidx.car.app.category.NAVIGATION").setPackage(app.packageName)
        val services = app.packageManager.queryIntentServices(intent, PackageManager.GET_META_DATA)
        assertEquals(DashCarAppService::class.java.name, services.single().serviceInfo.name)
        val perms = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions!!.toList()
        assertTrue("androidx.car.app.NAVIGATION_TEMPLATES" in perms)
        assertTrue("androidx.car.app.ACCESS_SURFACE" in perms)
    }

    @Test fun `ecran NavigationTemplate avec barre d actions`() {
        val (_, carContext) = startSession()
        val screen = carContext.getCarService(TestScreenManager::class.java).top
        val template = assertIs<NavigationTemplate>(screen.onGetTemplate())
        assertEquals(1, assertNotNull(template.actionStrip).actions.size)
    }

    @Test fun `surface enregistree et zones visible et stable respectees`() {
        val (session, carContext) = startSession()
        val callback = carContext.getCarService(TestAppManager::class.java).surfaceCallback
        assertSame(session.surfaceCallback, callback)

        callback!!.onVisibleAreaChanged(Rect(0, 0, 800, 480))
        assertEquals(Box(0f, 0f, 800f, 480f), session.driver.contentArea())
        // La zone stable (hors barre d'actions de l'hôte) prime sur la zone visible.
        callback.onStableAreaChanged(Rect(0, 70, 800, 480))
        assertEquals(Box(0f, 70f, 800f, 480f), session.driver.contentArea())
        // Zone stable vide : repli sur la zone visible.
        callback.onStableAreaChanged(Rect())
        assertEquals(Box(0f, 0f, 800f, 480f), session.driver.contentArea())
    }

    @Test fun `theme selon le mode jour nuit de la voiture et moteur demarre`() {
        val (session, carContext) = startSession()
        assertEquals(if (carContext.isDarkMode) DashTheme.NIGHT else DashTheme.DAY, session.renderer.theme)
        assertNotNull(app.hub.engine)
    }
}
