; =============================================================================
;  Instalador de LCBV-Herramienta de Recorte (Inno Setup 6)
;  Lo genera construir_exe.ps1 → build_exe\LCBV-Recorte-Instalador.exe
;
;  - No necesita permisos de administrador: se instala en la carpeta del usuario
;    (%LOCALAPPDATA%\Programs\LCBV-Herramienta de Recorte).
;  - Crea accesos en el menú Inicio y (opcional) en el escritorio.
;  - Opción "Abrir al iniciar Windows".
;  - Aparece en "Aplicaciones instaladas" para desinstalarlo.
; =============================================================================

#ifndef MyAppVersion
  #define MyAppVersion "1.1.0"
#endif
#define MyAppName "LCBV-Herramienta de Recorte"
#define MyAppExe "LCBV-Recorte.exe"
#define Origen "build_exe\dist\LCBV-Recorte"
#define NombreInicio "LCBV-Herramienta de Recorte"

[Setup]
; Identificador fijo: NO cambiarlo, permite que las versiones nuevas actualicen la instalada
AppId={{6F1B8C2E-4A7D-4E39-9B51-3C8D2E7A9F14}
AppName={#MyAppName}
AppVersion={#MyAppVersion}
AppVerName={#MyAppName} {#MyAppVersion}
AppPublisher=Las Canteras Beach Volley
AppPublisherURL=https://lascanterasbeachvolley.com
AppSupportURL=https://github.com/daniel-echeveste/recortar-voley
DefaultDirName={localappdata}\Programs\{#MyAppName}
DefaultGroupName={#MyAppName}
DisableProgramGroupPage=yes
DisableDirPage=yes
PrivilegesRequired=lowest
OutputDir=build_exe
OutputBaseFilename=LCBV-Recorte-Instalador
SetupIconFile=recursos\icono.ico
UninstallDisplayIcon={app}\{#MyAppExe}
UninstallDisplayName={#MyAppName}
Compression=lzma2/max
SolidCompression=yes
WizardStyle=modern
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
; Si el programa está abierto, pedir cerrarlo antes de instalar/desinstalar
AppMutex=RecortarVoleyAgente
CloseApplications=yes
RestartApplications=no

[Languages]
Name: "es"; MessagesFile: "compiler:Languages\Spanish.isl"

[Tasks]
Name: "escritorio"; Description: "Crear un acceso directo en el escritorio"; GroupDescription: "Accesos directos:"
Name: "inicio"; Description: "Abrir la herramienta al iniciar Windows (recomendado)"; GroupDescription: "Opciones:"

[Files]
Source: "{#Origen}\*"; DestDir: "{app}"; Excludes: "config.toml"; Flags: ignoreversion recursesubdirs createallsubdirs
; La configuración solo se copia si no existe: no se pisan los ajustes del usuario al actualizar
Source: "{#Origen}\config.toml"; DestDir: "{app}"; Flags: onlyifdoesntexist

[Icons]
Name: "{userprograms}\{#MyAppName}"; Filename: "{app}\{#MyAppExe}"
Name: "{userdesktop}\{#MyAppName}"; Filename: "{app}\{#MyAppExe}"; Tasks: escritorio

[Registry]
; Inicio con Windows (el programa permite cambiarlo después desde su ventana)
Root: HKCU; Subkey: "Software\Microsoft\Windows\CurrentVersion\Run"; ValueType: string; ValueName: "{#NombreInicio}"; ValueData: """{app}\{#MyAppExe}"" --minimizado"; Flags: uninsdeletevalue; Tasks: inicio

[Run]
Filename: "{app}\{#MyAppExe}"; Description: "Abrir {#MyAppName} ahora"; Flags: nowait postinstall skipifsilent

[UninstallDelete]
; Datos y cachés del programa (código de emparejamiento, registro, audio temporal)
Type: filesandordirs; Name: "{localappdata}\RecortarVoley"

[Code]
// Al desinstalar, quitar también el inicio automático aunque se activara desde la ventana
procedure CurUninstallStepChanged(CurUninstallStep: TUninstallStep);
begin
  if CurUninstallStep = usPostUninstall then
    RegDeleteValue(HKEY_CURRENT_USER, 'Software\Microsoft\Windows\CurrentVersion\Run', '{#NombreInicio}');
end;
