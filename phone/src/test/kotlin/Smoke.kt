package studio.sysrv.wearhyst

import android.graphics.*
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.*
import androidx.lifecycle.ViewModelProvider
import com.google.android.gms.wearable.Node
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.*
import java.io.File
import java.time.Duration
import studio.sysrv.wearos.toolkit.WatchProfile
import studio.sysrv.awa.target

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[36],qualifiers="ru-rRU-w393dp-h850dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Smoke {
    @Test fun gallery() {
        // This screenshot fixture deliberately covers the post-guide catalogue.
        check(GuideCompletion(RuntimeEnvironment.getApplication()).finish(GuidePage.entries.lastIndex))
        val ctrl=Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity=ctrl.get()
        val model=ViewModelProvider(activity)[Home::class.java]
        val looper=Shadows.shadowOf(Looper.getMainLooper())
        looper.idleFor(Duration.ofMillis(500))
        val file=Library(activity).open{}
        val watch=Watch(object:Node{
            override fun getId()="test"
            override fun getDisplayName()="Wear OS"
            override fun isNearby()=true
        },WatchProfile(36,pushApiAvailable=true),1,emptyList())
        kotlinx.coroutines.runBlocking {
            model.activate(Library(activity).open{},watch.copy(profile=WatchProfile(34)))
            check(model.faces.size==file.faces.count{it.target(WatchProfile(34))!=null} && model.faces.none{it.id=="daylight" || it.id=="loupe"})
            model.activate(Library(activity).open{},watch.copy(profile=WatchProfile(35)))
            check(model.faces.size==file.faces.count{it.target(WatchProfile(35))!=null})
            model.activate(file,watch)
            model.faces.forEach {checkNotNull(model.preview(it.id))}
        }
        model.work=null
        repeat(20){looper.idleFor(Duration.ofMillis(80));Thread.sleep(45)}
        check(model.faces.size==file.faces.count{it.target(watch.profile)!=null} && setOf("carry","perch","crosslight","overtone","skyfold","detent","capstan","raster","hopper","pluck","overlap","lustre").all{id->model.faces.any{it.id==id}})
        val view=activity.window.decorView
        check(view.width>0)
        System.getenv("SCREEN_DIR")?.let {dir->
            val bitmap=Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            looper.idleFor(Duration.ofMillis(400))
            view.draw(Canvas(bitmap))
            fun capture(name:String) {
                looper.idleFor(Duration.ofMillis(600))
                view.draw(Canvas(bitmap))
                File(dir,"$name.png").outputStream().use{bitmap.compress(Bitmap.CompressFormat.PNG,100,it)}
            }
            capture("gallery")
            model.appearance(2,true)
            model.selected=setOf("daylight")
            capture("selection")
            model.selected=emptySet()
            activity.setContent {
                MaterialExpressiveTheme(colorScheme=darkColorScheme()) {
                    Surface { SettingsPages(model,watch,androidx.compose.foundation.rememberScrollState(),SettingsSection.ROOT){} }
                }
            }
            capture("settings")
            for(section in SettingsSection.entries.filter{it!=SettingsSection.ROOT}) {
                activity.setContent {
                    MaterialExpressiveTheme(colorScheme=darkColorScheme()) {
                        Surface { SettingsPages(model,watch,androidx.compose.foundation.rememberScrollState(),section){} }
                    }
                }
                capture("settings-"+section.name.lowercase())
            }
            activity.setContent {
                MaterialExpressiveTheme(colorScheme=lightColorScheme()) {
                    Surface { Editor(model,model.faces.first(),watch) {} }
                }
            }
            capture("editor")
        }
        System.getenv("VALIDATE_APK")?.let {
            val result=com.google.android.wearable.watchface.validator.client.DwfValidatorFactory.create()
                .validate(File(it),activity.packageName)
            require(result.failures().isEmpty()){result.failures().toString()}
            require(result.validationToken().isNotBlank())
        }
        ctrl.pause().stop().destroy()
    }
}
