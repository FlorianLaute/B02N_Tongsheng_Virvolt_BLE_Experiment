package com.example.virvolt.ui.navigation

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation.NavType
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.virvolt.ui.screens.DashboardScreen
import com.example.virvolt.ui.screens.MapScreen
import com.example.virvolt.ui.screens.ScanScreen
import com.example.virvolt.ui.screens.SettingsScreen
import com.example.virvolt.ui.screens.TelemetryInspectorScreen
import com.example.virvolt.ui.screens.TripDetailScreen
import com.example.virvolt.ui.screens.TripsScreen
import com.example.virvolt.utils.VirvoltViewModel

private data class BottomTab(
    val route: String,
    val label: String,
    val icon: ImageVector
)

private val bottomTabs = listOf(
    BottomTab("dashboard", "Tableau", Icons.Default.Home),
    BottomTab("map", "Carte", Icons.Default.Place),
    BottomTab("trips", "Trajets", Icons.Default.List),
    BottomTab("settings", "Réglages", Icons.Default.Settings)
)

@Composable
fun AppNavigation(
    viewModel: VirvoltViewModel,
    onRequestPermissions: () -> Unit,
    onScanQrCode: (onMacFound: () -> Unit) -> Unit,
    modifier: Modifier = Modifier
) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route

    val showBottomBar = currentRoute in bottomTabs.map { it.route }

    Scaffold(
        modifier = modifier,
        bottomBar = {
            if (showBottomBar) {
                NavigationBar {
                    bottomTabs.forEach { tab ->
                        NavigationBarItem(
                            selected = currentRoute == tab.route,
                            onClick = {
                                navController.navigate(tab.route) {
                                    popUpTo(navController.graph.findStartDestination().id) {
                                        saveState = true
                                    }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            icon = { Icon(tab.icon, contentDescription = tab.label) },
                            label = { Text(tab.label) }
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = "dashboard",
            modifier = Modifier.padding(innerPadding)
        ) {
            composable(route = "dashboard") {
                DashboardScreen(
                    viewModel = viewModel,
                    onOpenScanner = { navController.navigate("scan") },
                    onScanQrCode = { onScanQrCode {} }
                )
            }

            composable(route = "scan") {
                ScanScreen(
                    viewModel = viewModel,
                    onDeviceSelected = {
                        navController.navigate("dashboard") {
                            popUpTo("dashboard") { inclusive = true }
                            launchSingleTop = true
                        }
                    },
                    onScanQrCode = {
                        onScanQrCode {
                            navController.navigate("dashboard") {
                                popUpTo("dashboard") { inclusive = true }
                                launchSingleTop = true
                            }
                        }
                    },
                    onRequestPermissions = onRequestPermissions
                )
            }

            composable(route = "map") {
                MapScreen(
                    viewModel = viewModel,
                    onRequestPermissions = onRequestPermissions
                )
            }

            composable(route = "trips") {
                TripsScreen(
                    viewModel = viewModel,
                    onOpenTripDetail = { tripId ->
                        navController.navigate("trip_detail/$tripId")
                    }
                )
            }

            composable(
                route = "trip_detail/{tripId}",
                arguments = listOf(navArgument("tripId") { type = NavType.LongType })
            ) { entry ->
                val tripId = entry.arguments?.getLong("tripId") ?: -1L
                TripDetailScreen(
                    tripId = tripId,
                    viewModel = viewModel,
                    onBack = { navController.popBackStack() },
                    onOpenOnMap = {
                        navController.navigate("map") {
                            popUpTo(navController.graph.findStartDestination().id) {
                                saveState = true
                            }
                            launchSingleTop = true
                            restoreState = true
                        }
                    }
                )
            }

            composable(route = "settings") {
                SettingsScreen(
                    viewModel = viewModel,
                    onOpenScanner = { navController.navigate("scan") },
                    onOpenTelemetryInspector = { navController.navigate("telemetry") }
                )
            }

            composable(route = "telemetry") {
                TelemetryInspectorScreen(
                    viewModel = viewModel,
                    onBack = { navController.popBackStack() }
                )
            }
        }
    }
}
