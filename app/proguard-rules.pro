# Keep WorkManager workers invoked via reflection
-keep class de.regenorakel.RainAlertWorker { *; }
-keep class de.regenorakel.RadarWidgetUpdateWorker { *; }

# Keep AppWidgetProvider
-keep class de.regenorakel.RadarWidgetProvider { *; }
