#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
python3 - <<'PY'
from pathlib import Path
import xml.etree.ElementTree as ET
root=Path('app/src/main')
manifest=ET.parse(root/'AndroidManifest.xml').getroot()
ns='{http://schemas.android.com/apk/res/android}'
perms={x.attrib[ns+'name'] for x in manifest.findall('uses-permission')}
expected={'android.permission.CAMERA','android.permission.RECORD_AUDIO',
 'android.permission.ACCESS_FINE_LOCATION','android.permission.ACCESS_COARSE_LOCATION',
 'android.permission.FOREGROUND_SERVICE','android.permission.FOREGROUND_SERVICE_MICROPHONE',
 'android.permission.FOREGROUND_SERVICE_LOCATION','android.permission.FOREGROUND_SERVICE_DATA_SYNC',
 'android.permission.FOREGROUND_SERVICE_CAMERA',
 'android.permission.POST_NOTIFICATIONS','android.permission.INTERNET'}
assert expected<=perms,expected-perms
assert 'android.permission.ACCESS_BACKGROUND_LOCATION' not in perms
assert 'android.permission.RECEIVE_BOOT_COMPLETED' not in perms
app=manifest.find('application')
assert app.attrib[ns+'allowBackup']=='false'
assert app.attrib[ns+'usesCleartextTraffic']=='false'
services=app.findall('service')
assert len(services)==4
assert {x.attrib[ns+'foregroundServiceType'] for x in services}=={'microphone','location','dataSync','camera'}
assert all(x.attrib[ns+'exported']=='false' for x in services)
java=root/'java/com/hubgoogle/record2'
for name in ['MainActivity','CameraActivity','AudioRecordService','LocationTrackService','Store','Notifications','MediaLibraryActivity','RemoteControlService','VideoRecordService']:
    assert (java/(name+'.java')).exists(),name
assert 'createCaptureSession' in (java/'CameraActivity.java').read_text()
assert 'MediaRecorder' in (java/'AudioRecordService.java').read_text()
assert 'requestLocationUpdates' in (java/'LocationTrackService.java').read_text()
assert 'Intent.ACTION_SEND' in (java/'MainActivity.java').read_text()
assert 'Intent.ACTION_CREATE_DOCUMENT' in (java/'MediaLibraryActivity.java').read_text()
assert 'MediaPlayer' in (java/'MediaLibraryActivity.java').read_text()
assert 'VideoView' in (java/'MediaLibraryActivity.java').read_text()
assert '"videos"' in (java/'Store.java').read_text()
assert 'REQUEST_VIDEO_CAMERA' in (java/'MainActivity.java').read_text()
video=(java/'VideoRecordService.java').read_text()
assert 'MediaRecorder.VideoSource.SURFACE' in video
assert 'FOREGROUND_SERVICE_TYPE_CAMERA' in video
assert 'setOngoing(true)' in video and '停止錄影' in video
assert 'requestStop();' in video
assert 'setAction(VideoRecordService.STOP)' in (java/'MainActivity.java').read_text()
assert 'activeWithStop(' in (java/'AudioRecordService.java').read_text()
assert 'activeWithStop(' in (java/'LocationTrackService.java').read_text()
assert 'mostRecentElapsedNanos' in (java/'LocationTrackService.java').read_text()
assert '"video_start"' not in (java/'RemoteControlService.java').read_text()
assert '".partial"' in video
assert 'START_NOT_STICKY' in video
assert 'BitmapFactory.decodeFile' in (java/'MediaLibraryActivity.java').read_text()
assert 'startForeground(' in (java/'AudioRecordService.java').read_text()
assert 'startForeground(' in (java/'LocationTrackService.java').read_text()
assert 'android.intent.category.LAUNCHER' in (root/'AndroidManifest.xml').read_text()
remote=(java/'RemoteControlService.java').read_text()
assert '127.0.0.1' in remote and 'ServerSocket' in remote
assert 'MessageDigest.isEqual' in remote and 'new SecureRandom()' in remote
assert 'approved_to_attempt' in remote and 'Unauthorized' in remote
assert 'remotePromptShowing' in (java/'MainActivity.java').read_text()
assert 'SystemClock.elapsedRealtime()' in remote
assert 'MAX_PENDING_REQUESTS' in remote
compat=(java/'PlatformCompat.java').read_text()
assert 'notificationsAllowed' in remote and 'PlatformCompat.notificationsEnabled(context)' in remote
assert 'areNotificationsEnabled()' in compat
notifications=(java/'Notifications.java').read_text()
assert 'POST_NOTIFICATIONS' in notifications and 'IMPORTANCE_NONE' in notifications
for source in ['AudioRecordService','LocationTrackService']:
    service=(java/(source+'.java')).read_text()
    assert 'Notifications.sensorsAllowed(this)' in service,source
    assert service.index('Notifications.sensorsAllowed(this)') < service.index('startForeground('),source
assert 'getImportance()' in remote and 'isPending(String id)' in remote
assert 'visibilityWatchdog' in remote and 'stopTimer.postDelayed(visibilityWatchdog' in remote
main=(java/'MainActivity.java').read_text()
assert 'requireSensorNotification(REQUEST_AUDIO_NOTIFICATIONS)' in main
assert 'requireSensorNotification(REQUEST_LOCATION_NOTIFICATIONS)' in main
assert 'remoteApprovalDialog' in main and 'setOnDismissListener' in main
assert 'requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 204)' not in main
assert not any(x.attrib.get(ns+'exported')=='true' and
  x.attrib.get(ns+'name')=='.RemoteControlService' for x in services)
assert app.attrib[ns+'usesCleartextTraffic']=='false'
print('PASS: manifest permissions, service export, sensor access, file storage, share, privacy defaults')
PY
