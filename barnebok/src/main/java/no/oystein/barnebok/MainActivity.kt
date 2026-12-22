package no.oystein.barnebok

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import no.oystein.barnebok.ui.BookScreen
import no.oystein.barnebok.ui.CropScreen
import no.oystein.barnebok.ui.LibraryScreen
import no.oystein.barnebok.ui.ReaderScreen
import no.oystein.barnebok.ui.SpreadScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { BarnebokTheme { Surface(color = MaterialTheme.colorScheme.background) { Screens() } } }
    }
}

private val Light = lightColorScheme(
    primary = Color(0xFF2F6F8F), onPrimary = Color.White,
    primaryContainer = Color(0xFFCBE6F3), onPrimaryContainer = Color(0xFF0B2A38),
    secondary = Color(0xFFE4572E), tertiary = Color(0xFFF2A33A),
    background = Color(0xFFFFF8E7), surface = Color(0xFFFFF8E7), surfaceVariant = Color(0xFFF3E7C8),
)

private val Dark = darkColorScheme(
    primary = Color(0xFF9CCFE6), onPrimary = Color(0xFF0B2A38),
    primaryContainer = Color(0xFF244F63), onPrimaryContainer = Color(0xFFCBE6F3),
    secondary = Color(0xFFFF9B7D), tertiary = Color(0xFFF7C680),
    background = Color(0xFF17191C), surface = Color(0xFF17191C), surfaceVariant = Color(0xFF2B3036),
)

@Composable
fun BarnebokTheme(content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light, content = content)

@Composable
private fun Screens() {
    val nav = rememberNavController()
    val id = listOf(navArgument("id") { type = NavType.LongType })
    // Et raskt dobbelttrykk på «tilbake» skal ikke lukke mer enn skjermen man står på.
    fun back(route: String) { if (nav.currentDestination?.route == route) nav.popBackStack() }
    NavHost(nav, startDestination = "hylle") {
        composable("hylle") {
            LibraryScreen(onRead = { nav.navigate("les/$it") }, onEdit = { nav.navigate("bok/$it") })
        }
        composable("bok/{id}", id) { e ->
            BookScreen(
                e.arguments!!.getLong("id"), onBack = { back("bok/{id}") },
                onRead = { nav.navigate("les/$it") }, onSpread = { nav.navigate("oppslag/$it") },
            )
        }
        composable("oppslag/{id}", id) { e ->
            SpreadScreen(e.arguments!!.getLong("id"), onBack = { back("oppslag/{id}") }, onCrop = { nav.navigate("beskjaer/$it") })
        }
        composable("beskjaer/{id}", id) { e -> CropScreen(e.arguments!!.getLong("id"), onBack = { back("beskjaer/{id}") }) }
        composable("les/{id}", id) { e -> ReaderScreen(e.arguments!!.getLong("id"), onBack = { back("les/{id}") }) }
    }
}
