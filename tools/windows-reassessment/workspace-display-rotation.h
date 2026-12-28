/* Windows Workspace single-display rotation. Called only by a paired installed-
 * Windows UIN1 generation, never WinPE/SYSTEM session 0 or arbitrary display. */
#ifndef UAVF_WORKSPACE_ROTATION_H
#define UAVF_WORKSPACE_ROTATION_H
#include <windows.h>
#include <stdint.h>
#include <wchar.h>
#define UAVF_UIN_ROTATION_MAGIC ((uint32_t)0x31544f52) /* ROT1 */
#define UAVF_UVF_ROTATION_CAP "UAVF_WINDOWS_ROTATION_V1"

typedef struct {
    DWORD owned_orientation;
    DWORD have_owned;
    DWORD manual_override;
} UavfRotationOwner;

/* CCD adapterDevicePath is an opaque device-interface link, not a HardwareID.
 * Use the exact CCD source's GDI adapter, and verify its own ACPI hardware ID.
 * The target path remains the sole active path; never substitute a desktop. */
static inline int uavf_exact_mali_hardware_id(const wchar_t *device_id) {
    return device_id &&
        (CompareStringOrdinal(device_id,-1,L"ACPI\\VEN_QCOM&DEV_0A01",-1,TRUE)==CSTR_EQUAL ||
         CompareStringOrdinal(device_id,-1,L"ACPI\\QCOM0A01",-1,TRUE)==CSTR_EQUAL ||
         CompareStringOrdinal(device_id,-1,L"ACPI\\VEN_UAV&DEV_0001",-1,TRUE)==CSTR_EQUAL ||
         CompareStringOrdinal(device_id,-1,L"ACPI\\UAV0001",-1,TRUE)==CSTR_EQUAL);
}
static inline int uavf_mali_source(wchar_t name[CCHDEVICENAME]) {
    DISPLAYCONFIG_PATH_INFO path;
    DISPLAYCONFIG_MODE_INFO mode[12];
    UINT32 count = 1, modes = 12;
    if (QueryDisplayConfig(QDC_ONLY_ACTIVE_PATHS,&count,&path,&modes,mode,NULL)!=ERROR_SUCCESS ||
        count!=1 || !(path.flags&DISPLAYCONFIG_PATH_ACTIVE))return 0;
    DISPLAYCONFIG_SOURCE_DEVICE_NAME source={0};
    source.header.type=DISPLAYCONFIG_DEVICE_INFO_GET_SOURCE_NAME;
    source.header.size=sizeof(source);
    source.header.adapterId=path.sourceInfo.adapterId;
    source.header.id=path.sourceInfo.id;
    if(DisplayConfigGetDeviceInfo(&source.header)!=ERROR_SUCCESS ||
        !source.viewGdiDeviceName[0])return 0;
    int matched=0;
    for(DWORD index=0;index<32;index++) {
        DISPLAY_DEVICEW device={0};device.cb=sizeof(device);
        if(!EnumDisplayDevicesW(NULL,index,&device,0))break;
        if(CompareStringOrdinal(device.DeviceName,-1,source.viewGdiDeviceName,-1,TRUE)!=CSTR_EQUAL)continue;
        if(matched || !(device.StateFlags & DISPLAY_DEVICE_ATTACHED_TO_DESKTOP) ||
           !uavf_exact_mali_hardware_id(device.DeviceID))return 0;
        matched=1;
    }
    if(!matched)return 0;
    wmemcpy(name,source.viewGdiDeviceName,CCHDEVICENAME);
    name[CCHDEVICENAME-1]=L'\0';
    return 1;
}
static inline int uavf_query_desktop_rotation(DEVMODEW *mode,wchar_t name[CCHDEVICENAME]) {
    SecureZeroMemory(mode,sizeof(*mode));
    mode->dmSize=sizeof(*mode);
    return uavf_mali_source(name) &&
           EnumDisplaySettingsExW(name,ENUM_CURRENT_SETTINGS,mode,0) &&
           (mode->dmFields & DM_DISPLAYORIENTATION) &&
           mode->dmDisplayOrientation<=DMDO_270 &&
           mode->dmPelsWidth>=320 && mode->dmPelsHeight>=320 &&
           mode->dmPelsWidth<=4096 && mode->dmPelsHeight<=4096;
}
static inline int uavf_turn_request(DEVMODEW *mode,unsigned quarter_delta) {
    if(!mode||mode->dmDisplayOrientation>DMDO_270||quarter_delta<1||quarter_delta>3)return 0;
    const DWORD before=mode->dmDisplayOrientation;
    const DWORD after=(before+quarter_delta)&3;
    if((before^after)&1){
        DWORD w=mode->dmPelsWidth;mode->dmPelsWidth=mode->dmPelsHeight;mode->dmPelsHeight=w;
    }
    mode->dmDisplayOrientation=after;
    mode->dmFields=DM_DISPLAYORIENTATION|DM_PELSWIDTH|DM_PELSHEIGHT;
    return 1;
}
static inline int uavf_rotation_apply(UavfRotationOwner *owner,unsigned quarter_delta) {
    if(!owner || owner->manual_override)return 0;
    DWORD id=0;
    if(!ProcessIdToSessionId(GetCurrentProcessId(),&id)||!id||id!=WTSGetActiveConsoleSessionId())return 0;
    AR_STATE ar=AR_ENABLED;
    if(!GetAutoRotationState(&ar) ||
       (ar & (AR_DISABLED|AR_SUPPRESSED|AR_REMOTESESSION|AR_MULTIMON|AR_LAPTOP)))
        return 0;
    wchar_t name[CCHDEVICENAME]={0};
    DEVMODEW m;
    if(!uavf_query_desktop_rotation(&m,name))return 0;
    if((owner->have_owned && owner->owned_orientation!=m.dmDisplayOrientation) ||
       (!owner->have_owned && m.dmDisplayOrientation!=DMDO_DEFAULT)){
        owner->manual_override=1;
        return 0;
    }
    // Only a native raster is already upright after an Android half-turn.
    if(quarter_delta==2 && m.dmDisplayOrientation==DMDO_DEFAULT)return 1;
    if(!uavf_turn_request(&m,quarter_delta))return 0;
    LONG tested=DISP_CHANGE_BADMODE;
    if(quarter_delta!=2 && m.dmDisplayOrientation!=DMDO_DEFAULT){
        DEVMODEW nativeMode=m;
        nativeMode.dmDisplayOrientation=DMDO_DEFAULT;
        tested=ChangeDisplaySettingsExW(name,&nativeMode,NULL,CDS_TEST,NULL);
        if(tested==DISP_CHANGE_SUCCESSFUL)m=nativeMode;
    }
    if(tested!=DISP_CHANGE_SUCCESSFUL)
        tested=ChangeDisplaySettingsExW(name,&m,NULL,CDS_TEST,NULL);
    if(tested!=DISP_CHANGE_SUCCESSFUL ||
       ChangeDisplaySettingsExW(name,&m,NULL,0,NULL)!=DISP_CHANGE_SUCCESSFUL)return 0;
    DEVMODEW active;
    wchar_t current[CCHDEVICENAME]={0};
    if(!uavf_query_desktop_rotation(&active,current) || wcscmp(name,current) ||
        active.dmDisplayOrientation!=m.dmDisplayOrientation ||
        active.dmPelsWidth!=m.dmPelsWidth || active.dmPelsHeight!=m.dmPelsHeight)return 0;
    owner->have_owned=1;owner->owned_orientation=m.dmDisplayOrientation;
    return 1;
}
#endif
