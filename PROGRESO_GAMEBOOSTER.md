# PROGRESO GameBooster — Rediseño total de ventanas (plan UI de 10 fases)
Creado: 2026-12-13   Fase actual: 4 terminada. Siguiente: 5a
Base: `Gamebooster_v5_Sensores.zip`. Cada fase recibe el zip de la anterior y devuelve `Gamebooster_UI_FaseNN.zip` completo (las subfases devuelven `…NNa.zip`, `…NNb.zip`; la entrada de la fase siguiente es el zip final de la fase, sin letra).

## 1. Cómo leer este archivo (ahorra tokens)
1. Cada fase lee SOLO este archivo + su `FASE_NN_*.md`. No hay otro progreso: el viejo se borró.
2. No explores el repo entero. Los archivos de cada fase están en la sección 7 (la Fase 1 la completa con precisión).
3. Antes y después de tocar código: `python3 tools/verificar_ui.py` (sin Gradle). Pega solo las líneas que cambian en el registro.
4. Al cerrar: actualiza SOLO las secciones 4, 5, 8 y 9. Las secciones 2, 3 y 6 no se reescriben salvo decisión anotada en la 8.

## 2. Reglas fijas (valen para las 10 fases)
- **Alcance**: solo `ui/`, `res/` y lo mínimo de ventanas fuera de la app (overlay, tile, notificaciones). NO se toca la lógica de `engines/`, `infrastructure/`, `privileged/`, `ads/`, `native/`, salvo una firma imprescindible, anotada en la sección 8.
- **Cero duplicados**: un rol = un componente; una función = una ventana dueña (los demás sitios solo enlazan a ella); un texto = una clave; una ruta = una ventana real (sin banderas que cambien una pantalla en otra).
- **Una ventana = un paquete** con: `XxxRoute` (conecta VM) · `XxxScreen` (estructura) · `XxxContract` (State/Intent/Effect, MVI de `core/mvi`) · `XxxViewModel` · partes en archivos de ≤ 300 líneas (tope duro 400).
- **Anatomía estándar de ventana** (la Fase 1 la confirma o ajusta): Encabezado (`ScreenHeading`) → estado/resumen (hero) → acción principal → secciones por tema → avanzado plegable → pie. Estados siempre completos: cargando, vacío, error, sin permiso, sin soporte en este dispositivo.
- **Estilo**: solo tokens (`Dimens`, `Color`, `Type`, formas, movimiento). Prohibidos `.dp`/`.sp`/`Color(0x…)` sueltos y Material crudo (`Card`, `Surface`, `Button`, `AlertDialog`…) fuera de `ui/design`. Identidad visual: se mantiene el neón oscuro actual salvo decisión en la sección 8.
- **Diálogos y hojas**: una sola familia (`GbDialog`, `GbSheet`). Confirmaciones destructivas con el mismo patrón y textos.
- **Accesibilidad**: objetivo táctil ≥ `Dimens.TouchTargetMin`, `contentDescription` en iconos accionables, escala de fuente hasta 200 % sin cortar texto, orden de foco lógico.
- **Responsive**: móvil compacto, móvil grande y dos paneles (`ShellLayout`/`DeviceProfile`) en todas las ventanas.
- **Textos**: idioma base inglés en `values/`; 17 idiomas más (ar, de, es, fr, hi, in, it, ja, ko, pl, pt, ru, th, tr, vi, zh-rCN, zh-rTW). Cambiar o borrar una clave = hacerlo en los 18 sitios (usar `tools/strings_tool.py`, que crea la Fase 2). No añadas un texto si ya existe uno igual.
- **Sin `@Preview`** (se quitaron a propósito). Sin trazas de depuración.
- **Gradle**: no se puede ejecutar en el entorno (sin red). Verificación = `tools/verificar_ui.py` + revisión manual de imports y `R.*`. Nunca digas "compila" sin haberlo compilado: di "verificado con el script".
- **Comportamiento**: los modos Normal / ADB / Root y los avisos de "no soportado" se conservan. Rediseñar no es quitar funciones; si una función se elimina, queda en la sección 8 con motivo.

## 3. Fases
| Fase | Tema | Estado |
|------|------|--------|
| 1 | Auditoría y mapa objetivo de ventanas (sin código) | HECHA |
| 2a | Fundamentos: tokens (`Dimens`, `Color`, `Type`, `Shapes`, `Motion`, `Theme`) | HECHA |
| 2b | Fundamentos: carpetas de `ui/design` + cero literales en `design/` | HECHA |
| 2c | Fundamentos: `strings_tool.py` + guía de estilo (sección 11) + cierre de la Fase 2 | HECHA |
| 3a | Componentes base: primitivos | HECHA |
| 3b | Componentes base: diálogos, hojas, estados, plantilla | HECHA |
| 4 | Shell, navegación y hub de Herramientas | HECHA |
| 5a | Estado compartido (`workspace`) + Inicio y Optimizar | PENDIENTE |
| 5b | Monitoreo + Catálogo (se borra `boost/` y el puente) | PENDIENTE |
| 6 | Juegos y perfiles de juego | PENDIENTE |
| 7 | Red: VPN, DNS privado y VPN híbrida | PENDIENTE |
| 8a | Permisos + Diagnóstico | PENDIENTE |
| 8b | ADB + Daemon (dos ventanas) | PENDIENTE |
| 9 | Ajustes, Recompensas VIP, legal y lista blanca | PENDIENTE |
| 10 | Ventanas fuera de la app + cierre y auditoría final | PENDIENTE |

## 4. Métricas (salida de `tools/verificar_ui.py`)
| Métrica | Inicio | Meta | Fase 1 | 2 | 3 | 4 | 5 | 6 | 7 | 8 | 9 | 10 |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| Archivos / líneas en `ui/` | 98 / 16 469 | menos | = | 101 / 16 726 | 113 / 17 742 (3b) | 113 / 17753 | | | | | | |
| Literales `.dp` fuera de design/theme | 183 (37 archivos) | 0 | = | 183 (37 archivos) | 170 (34 archivos) (3b) | 170 | | | | | | |
| Material crudo fuera de design/ | 71 (30 archivos) | 0* | = | 71 (30 archivos) | 66 (26 archivos) (3b) | 66 | | | | | | |
| Archivos con diálogo/hoja crudos | 11 | 0 | = | 11 | 10 (3b) | 10 | | | | | | |
| Archivos de `ui/` con más de 400 líneas | 7 | 0 | = | 7 | 7 (3b) | 7 | | | | | | |
| Nombres de composable repetidos | 0 | 0 | = | 0 | 0 (3b) | 0 | | | | | | |
| Strings sin uso | 356 | 0 | = | 0 | 0 (3b) | 0 | | | | | | |
| Claves sin traducir (por idioma) | 36 | 0 | = | 0 | 0 (3b) | 0 | | | | | | |
| Rutas en `Routes.kt` / `Destination.kt` | 11 | 12 (mapa 6.1) | = | 11 | 11 (3b) | 11 | | | | | | |
| Literales `.dp`/`.sp`/hex en `design/` y `theme/` (sin los 5 archivos de tokens) | 49 | 0 | = | 0 | 0 (3b) | 0 | | | | | | |
\* salvo excepciones anotadas en la sección 8.

## 5. Inventario actual de ventanas (medido en el zip base)
| Ruta | Paquete (archivos / líneas) | Observaciones |
|---|---|---|
| `home`, `monitoring`, `catalog` | `ui/boost` (16 / 3 081) + `boost/components`, `boost/catalog` | **Una sola pantalla `BoostRoute` con banderas** `monitoring` y `openCatalogByDefault` que la convierten en tres. `FunctionRow` 412 líneas. |
| `games` | `ui/games` (6 / 1 159) + `ui/profiles` (6 / 794) | Perfiles se abren desde Juegos; `GameProfilePanel` con diálogos propios. |
| `vpn` | `ui/vpn` (8 / 2 541) | `VpnViewModel` 658, `PrivateDnsPanel` 426, `VpnAppRow` 356. Enlaza a ADB. |
| `more` | `ui/more` (3 / 413) | Hub de Herramientas (`ToolsHub`): ADB, Monitoreo, Catálogo, Diagnóstico, Permisos. |
| `adb_wireless` | `ui/adb` (10 / 1 806) | Incluye panel del daemon maestro y panel «Órdenes con datos» (19 órdenes, plegable). |
| `diagnostics` | `ui/diagnostics` (4 / 690) | `DiagnosticsScreen` 445 líneas; 22 puntos de navegación a otras ventanas. |
| `permissions` | `ui/permissions` (6 / 691) | Estado de permisos repetido también en Inicio, Diagnóstico y Ajustes (comprobar). |
| `settings` | `ui/settings` (9 / 1 891) | `SettingsSections` 535, `SettingsViewModel` 518; lista blanca, idioma, apariencia, diálogos. |
| `vip` | `ui/vip` (3 / 579) | Recompensas. |
| (modal) | `ui/legal` (1 / 224) | Privacidad y términos. |
| (shell) | `ui/shell` (6 / 559), `ui/navigation` (2 / 230), `ui/adaptive` | Barra superior, barra inferior (5 pestañas: Inicio, Juegos, Red, Herramientas, Recompensas), dos paneles. |
| (sistema) | `ui/overlay` (1 / 345), `monitor/overlay/*`, `infrastructure/services/GameBoostTileService`, notificaciones ADB/VPN | Ventanas fuera de la app. |
| (diseño) | `ui/design` (7 / 980), `ui/components` (5 / 266), `ui/theme` (4 / 181) | `GbBadge` con 2 sobrecargas; `Dimens` solo tiene 12 valores. |
Archivos de `ui/` con más de 400 líneas: `VpnViewModel`, `SettingsSections`, `SettingsViewModel`, `DiagnosticsScreen`, `PrivateDnsPanel`, `AdbWirelessSetupViewModel`, `FunctionRow`.
Archivos con diálogo propio (15; 11 usan `AlertDialog`/`Dialog` crudo, que es lo que cuenta el verificador): `PermissionsCards`, `VpnAppsControls`, `GameProfilePanel`, `PrivacyTermsModal`, `AppShell`, `SettingsDialogs`, `SettingsWhitelist`, `SessionControls`, `FunctionValueDialog`, `FunctionRow`, `BoostScreen`, `MasterDaemonPanel`, `GamesScreenParts`, `GamesScreen`, `ConfirmDialog`.

## 6. Mapa objetivo de ventanas (decidido en la Fase 1)

### 6.1 Rutas finales (12) — `ui/navigation/Destination.kt` sustituye a `Routes.kt`
| Destino | Ruta (antes) | Acceso | Contenido |
|---|---|---|---|
| HOME | `home` | pestaña 1 | Resumen en vivo, Optimizar / Restaurar, juegos recientes, atajos de estado (máx. 3) |
| GAMES | `games` | pestaña 2 | Biblioteca y perfil por juego (hoja en móvil, panel lateral en dos paneles) |
| NETWORK | `network` (`vpn`) | pestaña 3 | VPN, modo bloqueo/híbrida, DNS privado, reglas por app |
| TOOLS | `tools` (`more`) | pestaña 4 | Hub: Monitoreo · Catálogo · Permisos · ADB · Daemon · Diagnóstico |
| REWARDS | `rewards` (`vip`) | pestaña 5 | Estado VIP, tiempo restante, ver anuncio, beneficios |
| SETTINGS | `settings` | engranaje superior | 5 categorías (6.4) |
| MONITORING | `monitoring` | Herramientas | Métricas completas, overlay, acciones de monitoreo, reportes recientes |
| CATALOG | `catalog` | Herramientas | Catálogo de acciones con filtros y valores; sesión avanzada |
| PERMISSIONS | `permissions` | Herramientas | Permisos Android, modo de acceso (Normal/ADB/Root), asistivo, batería/OEM |
| ADB | `adb` (`adb_wireless`) | Herramientas | Solo asistente de conexión y estado ADB |
| DAEMON | `daemon` (**nueva**, sale de ADB) | Herramientas | Daemon maestro + «Órdenes con datos» |
| DIAGNOSTICS | `diagnostics` | Herramientas | Estado del dispositivo y matriz de compatibilidad |
Sin ruta (modales): `LegalSheet`, perfil de juego (`GbSheet`), selectores de apps, confirmaciones (`GbDialog`). Familia Herramientas = MONITORING, CATALOG, PERMISSIONS, ADB, DAEMON, DIAGNOSTICS.

### 6.2 Una dueña por función (las demás solo muestran resumen + `GbNavLink`)
| Función | Dueña | Hoy aparece también en → qué pasa |
|---|---|---|
| Optimizar / Restaurar todo | HOME | Catálogo (`SessionControls`: «Aplicar y jugar», «Restaurar todo») → se quitan; Catálogo enlaza a Inicio |
| Sesión avanzada (foco, escudo auto) | CATALOG | solo ahí |
| Modo de acceso Normal/ADB/Root (selector) | PERMISSIONS | Catálogo (`SessionControls`), Ajustes, Diagnóstico → solo `ModeBadge` + enlace |
| Insignia de modo | Barra superior (global) | Inicio (`optimizeModeBadge`), Ajustes, Diagnóstico, ADB → un único `ModeBadge`; Inicio la repite solo dentro del resultado |
| Permisos Android y asistivo | PERMISSIONS | Ajustes (`PermissionsSection` entera), Permisos (`AdbAccessCard`) → `PermissionSummary` + enlace |
| Batería / keep-alive OEM | PERMISSIONS | Red (botón OEM), Diagnóstico (`OemKeepAlivePanel` con acciones) → Diagnóstico solo informa y enlaza |
| Conexión ADB (asistente, puerto, emparejar) | ADB | 10 archivos con su propio botón/lambda (`SessionControls`, `BoostScreen`, `GamesScreen`, `PrivateDnsPanel`, `VpnScreen`, Ajustes, Permisos, Diagnóstico) → un `GbNavLink(ADB)` |
| Daemon maestro y órdenes | DAEMON | hoy dentro de la pantalla ADB |
| DNS privado (modo, proveedor, estado) | NETWORK | `VpnDnsSettings` + `PrivateDnsPanel` dentro de Red → una sola sección; Perfil elige DNS por juego con el catálogo único `DnsProviders` (hoy 3 proveedores escritos a mano); Recompensas (`VipDnsBlockedCard`) queda como aviso con enlace a Red |
| Overlay (activar, métricas, esquina, estilo) | MONITORING | Ajustes (categoría OVERLAY, mismo `OverlayControlCard`) → se elimina de Ajustes |
| Métricas en vivo | MONITORING (completas) | Inicio muestra resumen de 4–6 con el mismo `GbMetricGrid` y la misma fuente `LiveMetrics` |
| Reportes recientes y reversión por fila | MONITORING | Catálogo muestra el reporte de su fila (contexto), sin lista aparte |
| Recordatorios de descanso, perfil DND | SETTINGS (Sesión de juego) | solo ahí |
| Lista blanca (editor) | SETTINGS | Juegos: solo acción rápida sobre la misma lista, sin editor |
| Consentimiento de anuncios / privacidad | SETTINGS (Privacidad) | Recompensas (`VipPrivacyCard` + controles ampliados) → aviso + enlace |
| Términos y privacidad (texto legal) | `LegalSheet` | primer arranque (`AppShell`) y Ajustes → misma hoja |
| Idioma y apariencia | SETTINGS | solo ahí |
| VIP (estado, tiempo, anuncio) | REWARDS | `SessionControls`/Inicio y barra superior → insignia + enlace |
| Biblioteca de juegos y tarjeta de juego | GAMES | `GamesShelf`/`GameShortcut` de Inicio → misma `GameCard` compacta |
| Estado del dispositivo / compatibilidad | DIAGNOSTICS | `DiagnosticsAccessCard` (modo) → quitar, queda la insignia global |

### 6.3 Variantes de componentes que se fusionan (Fases 3a/3b; cada ventana borra las suyas en su fase)
| Rol | Variantes actuales | Final |
|---|---|---|
| Hero | `LaunchDeckHeader`, `VpnHeroCard`, `AdbStatusHero`, `VipBalanceHero`, `ProfileHeaderCard`, `HeroPanel` | `GbHero` |
| Métrica | `StatusTile`, `MetricTile`, `GbStat`, `GbCounter`, `VipQuotaStats`, `VpnHeroStatsRow`, `VpnHybridLiveMetrics` | `GbMetricTile` + `GbMetricGrid` (desde `TileGrid`) |
| Insignia | `GbBadge` (2 sobrecargas), `optimizeModeBadge`, `WirelessBadge`, `HybridStatusBadge`, `FeatureSupportBadge`, `ToolStatusBadge`, `ModeBadges` | `GbBadge` (1 función), `GbStatusPill`, `ModeBadge` |
| Fila | `ToolRow`, cabecera de `FunctionRow`, `VpnAppCard`, `DaemonToolRow`, `WhitelistRow`, `PermissionItem`, `InfoRow`, `CategoryList`, `QuickTile` | `GbListRow` + `GbNavRow` |
| Aviso | `Notice`, `SupportNote`, `StepNote`, `ProfileScopeNotice` | `GbNotice` |
| Pasos | `StepRow` (Optimizar), `AdbStepCard`, `StepMarker`, `CheckMark` | `GbStepCard` |
| Chips | `GbChip`, `PolicyChoiceChip`, `ChoiceFlow`, selectores de `OverlayControlPanel`, `CatalogFilters` | `GbChip` + `GbChoiceRow` |
| Enlace a otra ventana | ~10 lambdas `onOpenX` repartidas | `GbNavLink(Destination)` |
| Diálogo | 15 archivos con diálogos propios (11 con `AlertDialog`/`Dialog` crudo): `ConfirmDialog`, `RestoreAllDialog`, `FunctionValueDialog`, `FunctionRowDialogs`, `DeleteProfileDialog`, `AddGameDialog`, `GameProfileDialog`, `VpnDialogs` (2), `DaemonActionDialog`, `AssistiveDisclosureDialog`, `LanguagePickerDialog`, `LanguageConfirmDialog`, `WhitelistDialogs`, `WhitelistPickerDialog`, `PrivacyTermsDialog`, diálogo del shell | `GbDialog` / `GbSheet` |

### 6.4 Ajustes — categorías finales (de 8 a 5 + un enlace)
Apariencia e idioma · Sesión de juego (recordatorios de descanso + perfil No molestar) · Lista blanca · Privacidad y anuncios · Acerca de (versión, términos, política). Fila de enlace «Permisos y modo de acceso» (`PermissionSummary`). Se eliminan las categorías OVERLAY (→ Monitoreo) y PERMISSIONS (→ Permisos).

### 6.5 Anatomía estándar: confirmada tal cual (sección 2) con dos ajustes
1) Si falta un permiso o el modo no alcanza, el aviso va justo debajo del hero (`GbNotice` + `GbNavLink` a la dueña). 2) «Avanzado» siempre es la última sección y plegable.

### 6.6 Entradas externas
Hoy el tile y las 5 notificaciones abren `MainActivity` sin destino (siempre aterrizan donde se quedó la app). Objetivo: extra `EXTRA_DESTINATION` (nombre de `Destination`) leído en `MainActivity` → `ShellNavigator`.
| Entrada | Destino |
|---|---|
| Tile `GameBoostTileService` | HOME |
| Notificación de emparejamiento ADB | ADB |
| Notificación VPN | NETWORK |
| Notificación del overlay | MONITORING |
| Recordatorio de descanso y servicio de sesión | HOME |
Los 5 sitios que crean su canal de notificación a mano (`AdbPairingNotificationController`, `VpnServiceNotificationFactory`, `BreakReminderEngine`, `GameSessionService`, `OverlayNotification`) pasan a una plantilla y un registro de canales únicos (Fase 10).

### 6.7 Textos comunes repetidos (medido en `values/`: 86 grupos con texto idéntico = 116 claves sobrantes)
Fusionar en la Fase 3b en claves `common_*` (los 18 idiomas con `tools/strings_tool.py`): Cancelar (5: `adb_notif_action_cancel`, `screen_cancel`, `vpn_local_disclosure_cancel`, `ui_cancel`, `vpn_clear_all_cancel`) · No disponible (5) · Desconocido (4) · Hecho (3: `adb_ui_step_done`, `daemon_tools_ok`, `settings_whitelist_done`) · Atrás (2) · Sí / No (2+2) · Quitar (2) · Encendido / Apagado (2+3) · «Abrir asistente ADB» (2: `home_open_adb`, `settings_open_adb_assistant`). Además `Temperature`, `Battery`, `FPS`, `Performance` (3 cada una). El resto de los 86 grupos se revisa en la fase de su ventana. Aviso: algunas claves pueden usarse por nombre dinámico; consultar con `strings_tool.py uso`.

## 7. Plan de archivos por fase
Rutas relativas a `app/src/main/java/com/thapp/gamebooster/ui/` (la UI), salvo que se diga otra cosa. **Regla de convivencia**: entre las Fases 3 y 9 pueden coexistir una variante vieja y su `Gb*`; cada fase de ventana **borra las variantes privadas de su ventana** y usa el componente final. La Fase 10 comprueba que no queda ninguna.

**Fase 2** — se parte en tres subfases (decisión en 8). Rutas relativas a `ui/`.
- **2a (HECHA)** — `theme/{Color,Dimens,Type,Theme}.kt` ampliados; crea `theme/{Shapes,Motion}.kt`. Solo tokens: aún no se migran consumidores. Entrega: `Gamebooster_UI_Fase02a.zip`.
- **2b** — Mueve (sin cambiar comportamiento): `design/GbControls,GbPanel` → `design/components/`; `design/GbLayout` y `adaptive/ShellLayout` → `design/layout/`; `design/BoosterGlyph,GbBackground,GbVisuals` → `design/visual/`; de `design/DeviceProfile.kt`, `DeviceProfile`+`rememberDeviceProfile` → `design/layout/` y `OemBackgroundGuide` → `permissions/OemBackgroundGuide.kt` (usan: `AppNavGraph`, `VpnScreen`, `DiagnosticsObservation`, `PermissionsViewModel`). Actualiza imports en todo `ui/`. Borra `adaptive/`. Sustituye los literales de `design/` por los tokens de 2a (`Dimens.*`, `Tint.*`/`accentFill`/`accentBorder`, `Motion.*`, `Oem*`, `avatarAccent`, `GbShapes`). Entrega: `Gamebooster_UI_Fase02b.zip`.
- **2c** — Crea `tools/strings_tool.py`, la sección 11 del PROGRESO (guía de estilo, ≤ 40 líneas), cierra la Fase 2 (métricas de la columna 2, secciones 3, 8, 9). Entrega final: `Gamebooster_UI_Fase02.zip`.

**Fase 3a (primitivos, HECHA)** — Rehace en `design/components/`: `GbButton`/`GbIconButton`, `GbSwitch`/`GbSwitchRow`, `GbChip`/`GbChoiceRow`, `GbBadge` (1 función)/`GbStatusPill`/`ModeBadge`, `GbPanel`/`GbHero`, `GbListRow`/`GbNavRow`, `GbSectionHeader`/`GbExpandable`, `GbMetricTile`/`GbMetricGrid`, `GbNotice`. Sustituye `components/FeatureSupportBadge.kt` por `GbStatusPill`. Actualiza llamadas existentes solo de forma mecánica. Entrega: `Gamebooster_UI_Fase03a.zip`.

**Fase 3b (ventanas emergentes, estados y plantilla, HECHA)** — Crea `design/components/{GbDialog,GbSheet,GbTextField,GbNumberControl,GbStates,GbStepCard,GbReportCard,GbNavLink}.kt` y `design/layout/GbScreen.kt`. Migra: `components/ConfirmDialog` → `GbDialog`; `components/OperationReportCard` → `GbReportCard`; `components/VerificationLabels` → `design/components/`; `components/BreakReminderSettingsCard` → `settings/` (solo mover). Borra el paquete `components/`. Fusiona los textos de 6.7 en `common_*`. Entrega: `Gamebooster_UI_Fase03.zip`.

**Fase 4** — Toca/crea: `navigation/Destination.kt` (sustituye `Routes.kt`; incluye `BottomNavItem`, familia Herramientas, títulos), `navigation/AppNavGraph.kt`; `shell/{AppShell,GbTopBar→ShellTopBar,ShellNavigation→ShellNavBar,ShellNavigator,ShellContract,ShellViewModel}.kt`; `more/` → `tools/{ToolsRoute,ToolsHub,ToolsViewModel}.kt` (renombra y borra `more/`); `MainActivity.kt` (leer `EXTRA_DESTINATION`). Mínimo en todas las `*Route`: sustituir lambdas `onOpenX` por `onNavigate(Destination)`. Puente: `monitoring` y `catalog` siguen apuntando a `BoostRoute` hasta la 5b (anotar en 8). Entrega: `Gamebooster_UI_Fase04.zip`.

**Fase 5a (estado compartido + Inicio)** — Crea `workspace/{WorkspaceContract,WorkspaceViewModel,WorkspaceIntentHandling,WorkspaceRecovery,SnapshotRestoreReportFactory}.kt` desde `boost/{BoostContract,BoostViewModel,BoostIntentHandling,WorkspaceRecovery,SnapshotRestoreReportFactory}.kt`. Crea `home/{HomeRoute,HomeScreen,HomeShortcuts,HomeOnboarding,HomeLiveStatus,HomeGamesShelf}.kt` y `home/optimize/{OptimizeCard,OptimizeFlow,OptimizeResult,PostOptimizeGuardCard}.kt` desde `HomeDashboard,HomeStatus,HomeOptimize,OptimizeFlow,LaunchDeckHeader`. Sale `TileGrid`/`StatusTile` → `GbMetricGrid`/`GbMetricTile`. Sale `GamesShelf`/`GameShortcut` → `GameCard` compacta (la crea la Fase 6; hasta entonces `HomeGamesShelf` envuelve la actual). Entrega: `Gamebooster_UI_Fase05a.zip`.

**Fase 5b (Monitoreo + Catálogo)** — Crea `monitoring/{MonitoringRoute,MonitoringScreen,MonitoringMetrics,OverlayControlCard,MonitoringReports}.kt` (el `OverlayControlCard` viene de `ui/overlay/OverlayControlPanel.kt`, 345 líneas, que se divide y se borra) y `catalog/{CatalogRoute,CatalogScreen,CatalogFilters,CatalogSession,ActionCatalog}.kt` + `catalog/row/{FunctionRow,FunctionRowParts,FunctionValueDialog}.kt` (desde `BoostScreen,BoostCatalogGrid,SessionControls,boost/catalog/BoostActionCatalog,boost/components/*`). Crea `permissions/AuthorizationModeSelector.kt` (hoy dentro de `SessionControls`; se usa en Catálogo hasta la 8a). Borra todo `boost/`, las banderas y el puente de la Fase 4. Entrega: `Gamebooster_UI_Fase05.zip`.

**Fase 6** — `games/{GamesRoute,GamesScreen,GamesContract,GamesViewModel,GameLibraryLoading}.kt`; de `GamesScreenParts` → `games/{GameCard,GameDialogs}.kt` (+ `ProfileScopeNotice` → `GbNotice`); `GameCardActions` se funde en `GameCard`. `profiles/` → `games/profile/{ProfileSheet,ProfilePresets,ProfileNetworkSection,ProfileGraphicsSection,ProfileSavedList,ProfilesContract,ProfilesViewModel,ProfilesIntentHandling}.kt` (de `GameProfilePanel,ProfileGraphicsOptions,ProfileSupport,Profiles*`); `GameProfileDialog` → `GbSheet`. Crea `network/DnsProviders.kt` (catálogo único; la Fase 7 lo adopta). Borra `profiles/`. Entrega: `Gamebooster_UI_Fase06.zip`.

**Fase 7** — `vpn/` → `network/`: `NetworkRoute,NetworkScreen,NetworkHero,NetworkModePanel` (de `VpnHybridPanels`), `PrivateDnsSection` (une `PrivateDnsPanel` y `VpnDnsSettings`, ≤ 300 líneas por archivo), `AppPolicyRow` (de `VpnAppRow`), `AppPolicyToolbar` + `NetworkDialogs` (de `VpnAppsControls`), `NetworkContract`, y `VpnViewModel` (658) en `NetworkSessionViewModel`, `NetworkAppsViewModel`, `PrivateDnsViewModel`. Sin tocar `engines/vpn/**`. Entrega: `Gamebooster_UI_Fase07.zip`.

**Fase 8a (Permisos + Diagnóstico)** — `permissions/`: `PermissionsRoute/Screen` (sin `AdbAccessCard`), `PermissionSummary.kt` (reutilizable), `PermissionRow` (de `PermissionItem`), `RootAuthorizationCard`, `AssistiveControlsCard`, `AssistiveDisclosureDialog`→`GbDialog`, `OemKeepAliveSection`, `AuthorizationModeSelector` pasa a usarse aquí y se quita de Catálogo. `diagnostics/`: `DiagnosticsScreen` (445) en `DiagnosticsDeviceSection`, `DiagnosticsTopologySection`, `DiagnosticsMatrix`; sin `DiagnosticsAccessCard`; acción «Resolver» por fila. Entrega: `Gamebooster_UI_Fase08a.zip`.

**Fase 8b (ADB + Daemon)** — `adb/`: `AdbRoute,AdbScreen,AdbSteps,AdbPortSelector,AdbSetupViewModel` (445 → `AdbSetupViewModel` + `AdbSetupStepsState`), usando `GbStepCard`. Crea `daemon/`: `DaemonRoute,DaemonScreen,DaemonStatusPanel` (de `MasterDaemonPanel`), `DaemonStatusViewModel` (de `MasterDaemonDiagnosticsViewModel`), `commands/{DaemonCommandList,DaemonCommandRow,DaemonCommandSpecs,DaemonCommandsViewModel}.kt` (de `DaemonTools*`). Se conserva toda la validación de órdenes. Entrega: `Gamebooster_UI_Fase08.zip`.

**Fase 9** — `settings/` (9 archivos) → `settings/{SettingsRoute,SettingsScreen,SettingsContract,SettingsViewModel}.kt` + `settings/sections/{AppearanceLanguageSection,SessionSection,WhitelistSection,PrivacySection,AboutSection}.kt` + `settings/SettingsDialogs.kt`; ViewModel (518) dividido por sección. Se quitan `OverlayMonitoringSection` y `PermissionsSection` (queda la fila con `PermissionSummary`). `vip/` → `rewards/{RewardsRoute,RewardsScreen,RewardsHero,RewardsBenefits,RewardsContract,RewardsViewModel}.kt`; se quitan `VipPrivacyCard` y `VipPrivacyExpandedControls`. `legal/PrivacyTermsModal.kt` → `legal/LegalSheet.kt`. Entrega: `Gamebooster_UI_Fase09.zip`.

**Fase 10** — Fuera de `ui/` (excepción anotada en 8): `monitor/overlay/{OverlayView,OverlayRenderer,OverlayWindows,OverlayService,OverlayNotification}.kt`, `infrastructure/services/GameBoostTileService.kt`, los 5 sitios de canal de notificación (6.6) → `infrastructure/notifications/{NotificationChannels,NotificationTemplate}.kt`, `assist/GameAssistAccessibilityService.kt` (solo textos). Cierre: `res/values*/` (67 archivos → `strings_<ventana>.xml`), `app/baseline-prof.txt`, `app/detekt-baseline.xml`, reglas keep, auditoría final. Entrega: `Gamebooster_UI_Final.zip`.

## 8. Decisiones y excepciones
(Una línea por decisión: fecha · fase · decisión · motivo.)
- 2026-12-13 · plan · Se mantiene la identidad neón oscura actual; el rediseño es de estructura, orden y consistencia. Cambiable antes de la Fase 2.
- 2026-12-13 · F1 · Rutas: 12 destinos; renombres `vpn→network`, `more→tools`, `vip→rewards`, `adb_wireless→adb`; nueva `daemon` (separada de ADB). Motivo: una ventana = un trabajo y nombres iguales a las pestañas.
- 2026-12-13 · F1 · Perfil de juego = hoja (`GbSheet`) en móvil y panel lateral en dos paneles; no tiene ruta propia.
- 2026-12-13 · F1 · Ajustes pasa de 8 a 5 categorías: salen OVERLAY (→ Monitoreo) y PERMISSIONS (→ Permisos).
- 2026-12-13 · F1 · «Optimizar / Restaurar todo» vive solo en Inicio; el selector de modo de acceso vive solo en Permisos (hasta la 8a se queda también en Catálogo para no perder la función).
- 2026-12-13 · F1 · Subfases: 3a/3b, 5a/5b, 8a/8b (cada fase original superaba ~25 archivos).
- 2026-12-13 · F1 · Excepción de alcance (Fase 10): se tocan `monitor/overlay`, `GameBoostTileService`, los 5 sitios de canal de notificación y `GameAssistAccessibilityService`, solo para plantilla visual, textos y `EXTRA_DESTINATION`. Sin cambios de lógica.
- 2026-12-13 · F1 · El tema es solo oscuro (`darkTheme = true` en `MainActivity`). No se añade tema claro sin decisión del usuario.
- 2026-12-13 · F2 · La Fase 2 se parte en 2a (tokens) / 2b (carpetas de `design/` y cero literales) / 2c (`strings_tool.py`, guía, cierre). Motivo: petición del usuario; cada subfase cabe en una sesión.
- 2026-12-13 · F2a · Excepción: los literales numéricos y hex solo se permiten en los 5 archivos de tokens `theme/{Dimens,Color,Type,Shapes,Motion}.kt`; el verificador los excluye del conteo.
- 2026-12-13 · F2a · Se confirma tema solo oscuro e identidad neón (nadie pidió lo contrario). `GbColors` + `LocalGbColors` + `GbTheme` dejan listo el cambio de roles si algún día hay claro/dinámico; no hay tema nuevo.
- 2026-12-13 · F2a · Los nombres antiguos de `Dimens` (`SpacingSmall`, `CardInnerPadding`…) quedan como alias de los roles nuevos; cada fase de ventana migra sus usos y la Fase 10 borra los alias. `solidTint` se conserva; los tintes pasan a `Tint.*` + `accentFill`/`accentBorder`.
- 2026-12-13 · F2a · Ajuste de escala previsto para 2b al fundir los tintes: rellenos .14→.16 y .18→.20, borde .38→.40 (diferencia ≤ 0,02, imperceptible). Radios 12 y 14 siguen sueltos fuera de `design/` hasta su fase de ventana.
- 2026-12-13 · F2a · `res/values/colors.xml` y `themes.xml` sin cambios (colors.xml vacío; tema XML solo AppCompat). Evaluar fondo de ventana oscuro para evitar destello blanco al arrancar en la Fase 10.
- 2026-12-13 · F2b · `OemBrand` quedó en `design/layout/DeviceProfile.kt` (lo usa `DeviceProfile.brand`); `OemBackgroundGuide` en `ui/permissions/OemBackgroundGuide.kt`. También lo importa `infrastructure/normal/actions/NormalDeviceControllers.kt` (dependencia infra→ui heredada; solo se cambió el import, sin tocar lógica).
- 2026-12-13 · F2b · Ajustes de tinte aplicados: relleno de aviso `Notice` .14→.16, relleno de avatar .18→.20, borde de panel con acento .38→.40. El resto de equivalencias fue exacto. No hizo falta añadir tokens a `theme/`.
- 2026-12-13 · F2b · `GbBadge` conserva radio 8 dp (`Dimens.SpacingSmall`): no hay token de radio 8 (`GbShapes.Small` es 10). La Fase 3a decide si pasa a `RadiusSm` (10) o se crea un token.
- 2026-12-13 · F2b · Fuera de `design/` quedan dos constantes de tinte propias: `ToolsHub` (`SELECTED_FILL_TINT`) y `GamesScreenParts` (`BANNER_ACCENT_TINT`); se migran a `Tint.*` en la fase de su ventana.
- 2026-12-13 · F2b · El verificador comprueba imports `ui.*` que no resuelven, pero no detecta imports que faltan; esos se comprobaron con un script de una sola vez (no se guarda). El plan citaba `PermissionsViewModel` entre los usuarios de los símbolos movidos, pero no usa ninguno.
- 2026-12-13 · F2c · Las «356 strings sin uso» eran falsas: el verificador no veía `R.string` partido en dos líneas. Corregido: hay 0. NO borrar claves guiándose por la cifra inicial.
- 2026-12-13 · F2c · Las «36 sin traducir» son todas `translatable="false"`: no son deuda (sustituye la nota de la sección 10). El verificador y `paridad` ya las excluyen.
- 2026-12-13 · F2c · `strings_tool.py` cubre solo `app/…/res`; `privileged/res` queda fuera (`renombrar` sí evita colisiones con sus claves). `renombrar` no edita código. `mover` no arrastra líneas en blanco.
- 2026-12-13 · F3a · `GbBadge` pasa a UNA función `GbBadge(label, color = AccentBrand, modifier)`; el orden de parámetros mantiene las 71 llamadas sin tocar. Radio 8 dp → `GbShapes.Small` (10) y relleno horizontal 12 → `TagPaddingH` (10): cambio visual ≤ 2 dp, aceptado (cierra la duda de 2b).
- 2026-12-13 · F3a · `GbButton(kind: GbButtonKind, size: GbButtonSize)` sustituye a `secondary: Boolean`. `secondary = true` → `kind = GbButtonKind.Secondary`; condiciones → `GbButtonKind.secondaryIf(cond)` (111 llamadas migradas con script). Nuevas variantes: Tonal, Text, Destructive. `Compact` (40 dp) se apoya en el área táctil mínima de Material (48 dp).
- 2026-12-13 · F3a · `GbNotice(text, modifier, kind: GbNoticeKind, accent: Color?)` sustituye a `Notice` (40 llamadas). Cyan → `Info` (por defecto), ámbar → `Warning`, verde → `Success`, rojo → `Error`. `accent` es TRANSITORIO: solo dos avisos con oro VIP (`FunctionRow`, `VipScreen`); la Fase 9/5b lo migra y la 10 lo borra. Nuevo: región viva (`liveRegion = Polite`) para que TalkBack anuncie los avisos que aparecen.
- 2026-12-13 · F3a · `GbSwitchRow` (antes `GbPreferenceSwitchRow`) ahora usa `GbSwitch` (colores propios; antes Switch de Material por defecto). `GbSwitch.onCheckedChange` admite `null` (interruptor solo visual dentro de una fila táctil).
- 2026-12-13 · F3a · Renombres mecánicos: `SectionHeading` → `GbSectionHeader` y `ChoiceFlow` → `GbChoiceRow` (pasan de `design/layout/GbLayout.kt` a `design/components/`); `MetricTile` → `GbMetricTile` (radio 20 → 16; relleno 16, `StatusTile` de Inicio usaba 14 y lo migra la 5a); `HeroPanel` → `GbHero(accent = AccentVip)` (2 usos: Recompensas y Juegos; ahora fondo tintado y borde de 2 dp); `FeatureSupportBadge` → `GbStatusPill` (mismo aspecto).
- 2026-12-13 · F3a · Nuevos y aún sin consumidores (los adoptan las fases de ventana): `GbIconButton`, `GbListRow`, `GbNavRow`, `GbExpandable`, `GbMetricGrid`, `ModeBadge` + `GbAccessMode`. `TileGrid`/`StatusTile` de `boost/` siguen hasta la 5a; los 7 insignias de modo siguen hasta su ventana.
- 2026-12-13 · F3a · Tokens añadidos en `Dimens`: `MetricTileMinWidth`, `MetricGap`, `MetricFontScaleMax`, `ChevronExpandedDegrees`. `GbExpandable` usa de momento `adb_ui_step_expand`/`adb_ui_step_collapse` («Mostrar/Ocultar») como etiqueta de acción: la 3b los fusiona en `common_*` y debe actualizar el uso.
- 2026-12-13 · F3a · No creados (figuran en `FASE_03_Componentes_base.md` pero no en la sección 7): `GbFilterChips`, `GbRadioRow`. Decidir en 3b si se crean ya o cuando una ventana los pida. `OnResumeEffect` se movió a su archivo (`design/components/OnResumeEffect.kt`).
- 2026-12-14 · F3b · Criterio «Material crudo y diálogos crudos dentro de design/ solamente»: se cumple para lo NUEVO (todo `AlertDialog`, `ModalBottomSheet`, `OutlinedTextField`, `Slider`, `Switch`… nuevo vive en `design/`). Lo viejo fuera de `design/` (66 usos en 26 archivos; 10 archivos con diálogo) sigue hasta la fase de su ventana (regla de convivencia); la meta 0 de la columna 10 no cambia.
- 2026-12-14 · F3b · `GbDialog(title, onDismiss, modifier, message, kind: GbDialogKind {Info, Confirm, Destructive}, confirmLabel, onConfirm, dismissLabel, confirmEnabled, dismissEnabled, content)`. Los 5 `ConfirmDialog` pasan a `GbDialog`; rojo (`Destructive`) en vaciar lista blanca, borrar perfil de juego y restaurar ajustes. Los diálogos con lista/campos propios (idioma, selector de apps, términos) se convierten en su ventana.
- 2026-12-14 · F3b · `GbScreen` + `GbScreenState {Content, Loading, Empty, Error, NoPermission, Unsupported}`: encabezado → mensaje → hero → cuerpo/estado, sobre `GbFeed`. Ninguna ventana lo usa aún (cada una lo adopta en su fase). El «host de mensajes» es de momento un `GbNotice` bajo el encabezado (`message` + `messageKind`).
- 2026-12-14 · F3b · `AdbStepCard` → `GbStepCard` (+ `GbStepStatus`, `gbStepStatuses`, `GbExpandLabel`); las referencias de `ui/adb/` migradas. La marca de «hecho» usa el nuevo glifo `BoosterGlyph.CHECK`; el borde del marcador pasa de 1,5 a 2 dp (`BorderEmphasis`). `StepStatus` de `boost/` (otro enum) no se toca: la 5a.
- 2026-12-14 · F3b · `GbNavLink(label, onClick)` queda sin `Destination` (aún no existe): la Fase 4 le cambia el destino. `GbNumberControl` es un deslizador por pasos (accesible por sí mismo, sin botones +/−: no hay textos para ellos); `FunctionValueDialog` lo adopta en la 5b.
- 2026-12-14 · F3b · Textos: 15 grupos fusionados en `common_*` (cancelar×5, no disponible×3, hecho×3, atrás×2, sí×2, no×2, activado×2, desactivado×3, «Abrir asistente ADB»×2, temperatura×2, batería×2, FPS×2, ocultar×2) más `common_retry` y `common_show`: −22 claves en los 18 idiomas, paridad 0. Si las traducciones diferían se conservó la menos sin traducir. NO fusionadas: `catalog_*`, `diagnostics_message_*`, `models_message_*` y `legacy_message_*` (con `formatted="false"`; traducciones distintas, se revisan en su ventana), `settings_close`, `ui_performance_mode`, `p6_dns_mode_unknown`, `settings_whitelist_remove`.
- 2026-12-14 · F3b · Cierra la duda de 3a: `GbFilterChips` y `GbRadioRow` creados. `GbHero` es el «GbHeroPanel» del md.
- 2026-12-14 · F4 · `Destination` sustituye a `Routes`; rutas `vpn→network`, `more→tools`, `vip→rewards`, `adb_wireless→adb`. `daemon` se crea en la 8b.
- 2026-12-14 · F4 · PUENTE – borrar en Fase 5: `monitoring` y `catalog` apuntan a `BoostRoute` con banderas.
- 2026-12-14 · F4b · Excepción adelantada desde la Fase 10: tile y notificaciones envían `EXTRA_DESTINATION` (nombre de `Destination`), con `requestCode` propio para que sus extras no se pisen. Sin cambios de lógica.

## 9. Registro de fases terminadas
(Cada fase añade: qué hizo · archivos creados / tocados / borrados · métricas que cambiaron · pendientes. Máximo 15 líneas.)
### Fase 1 — Auditoría y mapa objetivo — HECHA (2026-12-13)
- Sin cambios de código. Cambios en el zip: este PROGRESO (secciones 3, 4, 6, 7, 8, 9).
- Medido: 98 archivos / 16 469 líneas en `ui/`; 184 composables; 11 rutas; 11 archivos con `AlertDialog`/`Dialog` crudo (15 con diálogos propios); 183 `.dp` sueltos; 7 archivos > 400 líneas; 356 strings sin uso; 36 claves sin traducir.
- Hallazgos clave: (1) `BoostRoute` es 3 pantallas con banderas; (2) «Optimizar/Restaurar» está duplicado en Inicio y en Catálogo; (3) el overlay se configura en Monitoreo y en Ajustes; (4) permisos y modo de acceso se repiten en Ajustes, Permisos, Diagnóstico e Inicio; (5) ADB se enlaza desde 10 archivos con lambdas propias; (6) consentimiento de anuncios duplicado en Recompensas y Ajustes; (7) 6 variantes de hero, 7 de métrica y 7 de insignia; (8) tile y notificaciones abren la app sin destino.
- Pendiente para la Fase 2: confirmar o cambiar la identidad visual (ver 8).
### Fase 2 — HECHA (2026-12-13)
- 2a: tokens en `theme/{Color,Dimens,Type,Theme}.kt` + `Shapes.kt`, `Motion.kt`. `Dimens` de 12 a ~70 roles (los antiguos son alias).
- 2b: `design/` → `components/`, `layout/`, `visual/`; `OemBackgroundGuide` → `permissions/`; borrado `adaptive/`; literales de `design/`+`theme/` 49 → 0; chequeo de imports `ui.*`.
- 2b, visual: solo 3 ajustes de tinte ≤ 0,02 (sección 8).
- 2c: `tools/strings_tool.py` (nuevo), sección 11, `verificar_ui.py` corregido (`R.string` multilínea y `translatable="false"`). Sin Kotlin ni `res/`.
- Prueba 2c, clave `K=library_message_app_1_s_removed_from_the_manual_list_2` (tiene `\'` y `%1$s`), con `python3 tools/strings_tool.py`:
- `uso K` → 1 uso (`GamesViewModel.kt:225`) · `borrar K` → rechazado · `renombrar K zz_prueba_clave` (antes con `--prueba`: 0 cambios) → `paridad` 0 desfase.
- `mover zz_prueba_clave --a zz_prueba.xml` → `paridad` 0 → `renombrar zz_prueba_clave K` → `mover K --a library_messages.xml --antes-de …recoverabl_3`: 0 diferencias.
- `borrar zz_manual` (creada a mano en los 18): 0 diferencias. Plural `ui_reminder_interval` ida y vuelta: 0 diferencias. Árbol `res/` final = entrada.
- Verificador: sin errores duros; literales `design/`+`theme/` 0; imports sin resolver 0; desfase de idiomas 0; strings sin uso 0.
- Gradle no se ejecutó. Pendiente: prueba manual de 2b (Inicio, Juegos, Red, guía de segundo plano).
### Fase 3a — HECHA (2026-12-13)
- Rehechos en `design/components/` (sin literales): `GbButton.kt` (+`GbIconButton`), `GbSelection.kt` (`GbSwitch`, `GbSwitchRow`, `GbChip`, `GbChoiceRow`), `GbBadges.kt` (`GbBadge`, `ModeBadge`, `GbStatusPill`), `GbPanel.kt` (`GbPanel`, `GbHero`), `GbNotice.kt`, `GbListRow.kt` (`GbListRow`, `GbNavRow`), `GbSection.kt` (`GbSectionHeader`, `GbExpandable`), `GbMetrics.kt` (`GbMetricTile`, `GbMetricGrid`), `OnResumeEffect.kt`.
- Borrados: `design/components/GbControls.kt`, `ui/components/FeatureSupportBadge.kt`. Tocados: `design/layout/GbLayout.kt` (sin `SectionHeading`/`ChoiceFlow`), `theme/Dimens.kt` (+4 tokens) y 36 archivos de ventanas (solo llamadas: `kind =`, `GbNotice`, renombres e imports).
- Métricas: literales `.dp` fuera 183 → 180; el resto igual (Material crudo y diálogos siguen hasta la fase de cada ventana). Verificador: sin errores duros; imports sin resolver 0.
- Comprobado con un script de una sola vez: ningún uso sin importar de los nuevos nombres; ningún `secondary =` ni `Notice(` residual.
- Gradle no se ejecutó. Pendiente: compilar y prueba manual (Ajustes con interruptores, un aviso, botones secundarios, Recompensas y Juegos con `GbHero`).
### Fase 3b — HECHA (2026-12-14)
- Creados en `design/components/`: `GbDialog`, `GbSheet`, `GbTextField`, `GbNumberControl`, `GbStates` (`GbLoading/Empty/Error/NoPermission/Unsupported`), `GbStepCard`, `GbReportCard`, `GbNavLink`, `VerificationLabels` (movido); en `design/layout/`: `GbScreen`; `GbFilterChips` y `GbRadioRow` dentro de `GbSelection.kt`; `GbExpandLabel` en `GbSection.kt`; glifo `CHECK`; token `StepMarkerSize`.
- Borrados: paquete `ui/components/` entero (`ConfirmDialog`, `OperationReportCard`, `VerificationLabels`, `BreakReminderSettingsCard` → movido a `ui/settings/` con `GbTextField`) y `ui/adb/AdbStepCard.kt`. Tocados: 5 diálogos, 2 informes, archivos de ADB y los que usaban `R.string` fusionados.
- Textos: −22 claves (15 `common_*`, ver sección 8); `paridad` 0 en 18 idiomas; 0 `R.string` sin definir.
- Métricas: ui 113 archivos / 17 742 líneas; `.dp` fuera 180 → 170; Material crudo 71 → 66; diálogos crudos 11 → 10; errores duros 0.
- Gradle no se ejecutó. Pendiente: compilar y prueba manual (confirmar en Ajustes, tarjeta de reporte en Optimizar, asistente ADB y recordatorio de descanso).
### Fase 4 — PARCIAL (2026-12-14)
- Creado `navigation/Destination.kt`; borrado `Routes.kt`. Las 5 `*Route` con lambdas reciben `onNavigate`; `ShellNavigator.navigate` nuevo.
- Tocados: `AppNavGraph`, `AppShell`, `ToolsHub`, `verificar_ui.py`. `BoostRoute` mantiene `BoostNavigation` (un solo parámetro).
- Pendiente 4b: `more/`→`tools/`, insignias del hub, `EXTRA_DESTINATION` en `MainActivity`, nombres `ShellTopBar`/`ShellNavBar`, revisar transiciones y atrás.
- Gradle no se ejecutó.
### Fase 4b — HECHA (2026-12-14)
- `more/` → `tools/` (`ToolsRoute`, `ToolsHub`, `ToolsViewModel`); `ShellTopBar`, `ShellNavBar`; hub y panel usan `onNavigate(Destination)`. Las insignias ya existían.
- `MainActivity` lee el destino (también en `onNewIntent`); tile y notificaciones lo envían.
- Pendiente: prueba manual; `ToolsHub` conserva `Surface`, `.dp` y tinte propio.
- Gradle no se ejecutó.

## 10. Deuda heredada (no es de UI, no la arregles aquí)
- Gradle no se ha ejecutado en ninguna fase anterior; `detekt` y la prueba en teléfono siguen pendientes.
- 36 claves sin traducir en los 17 idiomas (`daemon_tool_*`, `profiles_dns_*`, `overlay_frametime`, `settings_*`): la Fase 10 decide cuáles son traducibles (algunas son URL o nombres técnicos).

## 11. Guía de estilo (`ui/theme/`)
| Token | Cuándo se usa |
|---|---|
| `Dimens.Space*` | Escala base; solo para definir roles nuevos. |
| `PanelPadding`(`Compact`), `PanelSpacing`, `StatPadding*` | Interior de paneles, separación entre ellos, cifras. |
| `ScreenGutter`(`Compact`/`Wide`), `ScreenPadding*`, `FeedGap*` | Márgenes de pantalla y huecos del listado. |
| `HeadingGap`, `SectionHeadingGap`, `ChoiceGap`, `PairGap` | Bajo encabezados, entre opciones, entre dos columnas. |
| `RowHeight`(`Compact`), `ControlHeight`(`Compact`), `TouchTargetMin`, `TagPadding*` | Filas, controles, área táctil e insignias. |
| `Radius*`, `GbShapes.{Tag,Small,Control,Medium,Panel,Large,Round}` | Esquinas: usar la forma por rol. |
| `BorderThin`/`Emphasis`, `Elevation{Flat,Raised,Overlay}` | Borde normal o destacado; plano, elevado, flotante. |
| `IconSm/Md/Lg/Xl`, `AvatarSize`, `HeroGraphicSize` | Iconos, avatar y gráfico del hero. |
| `Breakpoint*`, `ContentMaxWidth*`, `FeedCardMinWidth*`, `DialogMaxWidth`, `PaneSideWidth` | Puntos de corte y anchos. |
| `StatusSuccess/Warning/Error/Info` | Resultado o estado de algo. |
| `ModeNormalGreen`, `ModeAdbBlue`, `ModeRootRed` | Solo para el modo de acceso. |
| `Accent{Brand,Vip,Adb,Monitoring,Catalog,Diagnostics,Permissions}` | Identidad de cada familia de función. |
| `Tint.*`, `accentFill()`, `accentBorder()` | Rellenos y bordes tintados con un acento. |
| `avatarAccent()`, `Oem*` | Inicial de juego sin icono; marcas de fabricante. |
| `MaterialTheme.typography` `display*` / `headline*` | Contadores / título de ventana. |
| `titleLarge` / `titleMedium`, `titleSmall` | Título de sección / filas y tarjetas. |
| `body*` / `label*`, `TypeSpacing.Eyebrow` | Texto corrido / insignias, chips, botones, antetítulo. |
| `Motion.standard()/count()/pulse()`, `Duration*` | Fundidos y rutas / contadores / escudo activo. |
| `LocalReduceAnimations`, `DeviceProfile.reduceMotion` | Si es `true`: `snap()` o sin transición. |
| `GameBoosterTheme` / `GbTheme.{colors,dimens,shapes,motion}` | Raíz de la app / acceso a tokens desde composables. |

1. Pide el rol, no el número.
2. Los alias antiguos de `Dimens` (`Spacing*`, `Card*`, `ButtonHeight`…) no se usan en código nuevo.
3. Todo literal nuevo se añade primero en `theme/`.
4. `solidTint` solo desde `Color.kt`; fuera, `accentFill`/`accentBorder`.
5. El tema es solo oscuro.

Textos: `python3 tools/strings_tool.py {uso|paridad|renombrar|mover|borrar} … [--prueba]` (`--help`).

## 12. Firmas de componentes (Fase 3; no abrir los archivos, usar esta lista)
Paquete `ui/design/components/`. Parámetros comunes: `modifier` siempre tras los obligatorios.
- `GbButton(label, onClick, modifier, enabled = true, kind: GbButtonKind = Primary, size: GbButtonSize = Regular)` · `GbButtonKind {Primary, Secondary, Tonal, Text, Destructive}` + `GbButtonKind.secondaryIf(cond)`
- `GbIconButton(glyph: BoosterGlyph, contentDescription, onClick, modifier, enabled, selected = false, tint = AccentBrand)`
- `GbSwitch(checked, onCheckedChange: ((Boolean) -> Unit)?, modifier, enabled, activeColor = StatusSuccess)`
- `GbSwitchRow(title, checked, onCheckedChange, modifier, subtitle, enabled, titleStyle, subtitleStyle)`
- `GbChip(selected, onClick, label: @Composable () -> Unit, modifier, enabled)` · `GbChoiceRow(modifier) { chips o insignias }`
- `GbBadge(label, color = AccentBrand, modifier)` (una sola función) · `ModeBadge(mode: GbAccessMode {Normal, Adb, Root}, modifier)` · `GbStatusPill(support: FeatureSupport, modifier)`
- `GbPanel(modifier, accent: Color? = null) { ColumnScope }` · `GbHero(modifier, accent = AccentBrand) { ColumnScope }`
- `GbNotice(text, modifier, kind: GbNoticeKind {Info, Success, Warning, Error} = Info, accent: Color? = null /* transitorio */)`
- `GbListRow(title, modifier, subtitle, value, enabled, onClick, onClickLabel, leading, trailing)` · `GbNavRow(title, onClick, modifier, subtitle, value, enabled, leading)`
- `GbSectionHeader(title, subtitle = null, modifier)` · `GbExpandable(title, modifier, subtitle, initiallyExpanded = false) { ColumnScope }`
- `GbMetricTile(label, value, modifier, detail, valueColor)` · `GbMetricGrid(tiles: List<@Composable (Modifier) -> Unit>, modifier, minTileWidth = Dimens.MetricTileMinWidth)`
- `OnResumeEffect(key, onResume)`
- `GbDialog(title, onDismiss, modifier, message?, kind: GbDialogKind {Info, Confirm, Destructive} = Confirm, confirmLabel?, onConfirm?, dismissLabel?, confirmEnabled, dismissEnabled, content: ColumnScope.()?)`
- `GbSheet(onDismiss, modifier, title?) { ColumnScope }` · `GbTextField(value, onValueChange, label, modifier, supportingText?, isError, enabled, singleLine, keyboard: GbKeyboard {Text, Number, Secret})`
- `GbNumberControl(label, value: Float, onValueChange, range, modifier, step = 1f, valueText, enabled)` · `GbFilterChips(options, selected, onSelect, label: (T) -> String, modifier)` · `GbRadioRow(title, selected, onClick, modifier, subtitle, enabled)`
- Estados: `GbLoading(modifier, message?)` · `GbEmptyState(title, modifier, message?, actionLabel?, onAction?)` · `GbErrorState(message, onRetry, modifier, title?, retryLabel = common_retry)` · `GbNoPermissionState(message, actionLabel, onAction, modifier, title?)` · `GbUnsupportedState(message, modifier, title?)`
- `GbStepCard(number, title, subtitle, status: GbStepStatus {DONE, CURRENT, PENDING}, modifier) { ColumnScope }` + `gbStepStatuses(done: List<Boolean>)` · `GbExpandLabel(expanded)`
- `GbReportCard(report: OperationReport, modifier)` · `VerificationStatus.labelResource()` · `GbNavLink(label, onClick, modifier)` (Fase 4 cambia a `Destination`)
- Layout: `GbScreen(eyebrow, title, subtitle, modifier, state: GbScreenState = Content, message?, messageKind, singleColumn, hero?) { LazyGridScope }` · `GbScreenState {Content, Loading, Empty(title, message?), Error(message, onRetry), NoPermission(message, actionLabel, onAction), Unsupported(message)}`
- Textos comunes (`R.string.common_*`): cancel, unavailable, done, back, yes, no, on, off, open_adb_assistant, temperature, battery, fps, retry, show, hide.
Layout (`ui/design/layout/`): `GbFeed`, `fullItem`, `ScreenHeading(eyebrow, title, subtitle)`, `AdaptivePair`, `isCompactWidth()`.

- 2026-12-14 · Aplicado GameBooster_vpn_core.patch (núcleo VPN en Rust, 25 archivos); `cargo ndk -p` cambiado a `--platform` (cargo-ndk 4). Requiere Rust y cargo-ndk. No compilado.
