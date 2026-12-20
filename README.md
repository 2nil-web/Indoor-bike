# Indoor bike

Application Android (Kotlin + Jetpack Compose) qui scanne les appareils Bluetooth Low Energy et affiche un tableau de bord des constantes mesurées par un vélo d'appartement.

## Ce qui est affiché

- Vitesse instantanée et moyenne (km/h)
- Cadence (rpm)
- Puissance instantanée et moyenne (W)
- Fréquence cardiaque (bpm)
- Distance parcourue et distance cible (m)
- Temps écoulé, temps cible et temps restant
- Énergie (kcal)

La résistance et le MET ne sont plus affichés.

## Onglets

- **Tableau de bord** : constantes mesurées, disposées en grille (2 à 4 colonnes selon la taille d'écran) pour tenir en portrait comme en paysage sans défilement.
- **Contrôles** : scan/rescan, connexion/déconnexion, objectifs distance/temps, remise à zéro de la distance ou de la session.

## Protocoles pris en charge

| Service | UUID | Caractéristique | Données |
|---|---|---|---|
| FTMS | `0x1826` | Indoor Bike Data `0x2AD2` | vitesse, cadence, puissance, distance, énergie, FC, temps |
| Heart Rate | `0x180D` | Heart Rate Measurement `0x2A37` | fréquence cardiaque |
| Cycling Power | `0x1818` | Power Measurement `0x2A63` | puissance |

## Construction

```powershell
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
.\gradlew.bat :app:assembleDebug --no-daemon
```

APK debug : `app\build\outputs\apk\debug\app-debug.apk`.
