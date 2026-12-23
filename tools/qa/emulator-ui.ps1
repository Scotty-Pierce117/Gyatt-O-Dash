param(
  [Parameter(Position=0)][string]$Action = "dump",
  [Parameter(Position=1)][string]$A1 = "",
  [Parameter(Position=2)][string]$A2 = "",
  [Parameter(Position=3)][string]$A3 = "",
  [Parameter(Position=4)][string]$A4 = ""
)
# Emulator UI driver for Gyatt-O-Dash QA.
# Set $env:ADB to override adb; defaults to the gydash-tools SDK on Windows.
$adb = if ($env:ADB) { $env:ADB } else { Join-Path $env:USERPROFILE ".gydash-tools\android-sdk\platform-tools\adb.exe" }
$pkg = "dev.gyattodash.app"
switch ($Action) {
  "tap" { & $adb shell input tap ([int]$A1) ([int]$A2); exit }
  "longpress" { & $adb shell input swipe ([int]$A1) ([int]$A2) ([int]$A1) ([int]$A2) 900; exit }
  "swipe" { & $adb shell input swipe ([int]$A1) ([int]$A2) ([int]$A3) ([int]$A4) 350; exit }
  "back" { & $adb shell input keyevent 4; exit }
  "text" { & $adb shell input text $A1; exit }
  "launch" { & $adb shell monkey -p $pkg -c android.intent.category.LAUNCHER 1 | Out-Null; exit }
  "clear" {
    & $adb shell pm clear $pkg | Out-Null
    & $adb shell monkey -p $pkg -c android.intent.category.LAUNCHER 1 | Out-Null
    Start-Sleep -Seconds 6
    exit
  }
  "draft" {
    # Print the session-draft.json (the uncommitted edit-session buffer) for an entry.
    $entry = if ($A1) { $A1 } else { "default" }
    & $adb shell run-as $pkg cat "files/dashboards/$entry/session-draft.json"
    exit
  }
}
$raw = (& $adb exec-out uiautomator dump /dev/tty 2>$null | Out-String)
$start = $raw.IndexOf("<?xml")
if ($start -ge 0) { $raw = $raw.Substring($start) }
$end = $raw.IndexOf("</hierarchy>")
if ($end -ge 0) { $raw = $raw.Substring(0, $end + 12) }
try { [xml]$xml = $raw } catch { Write-Output "parse failed: $raw"; exit 1 }
function Walk($node, $depth) {
  if ($node.bounds -and ($node.text -or $node.'content-desc' -or $node.class -match "EditText")) {
    $b = $node.bounds
    if ($b -match "\[(\d+),(\d+)\]\[(\d+),(\d+)\]") {
      $x1=[int]$Matches[1]; $y1=[int]$Matches[2]; $x2=[int]$Matches[3]; $y2=[int]$Matches[4]
      $cx=[int](($x1+$x2)/2); $cy=[int](($y1+$y2)/2)
      $t = $node.text; $d = $node.'content-desc'
      $flags = @()
      if ($node.clickable -eq "true") { $flags += "click" }
      if ($node.class) { $flags += $node.class.ToString().Split('.')[-1] }
      Write-Output ("{0},{1} [{2},{3}][{4},{5}] {6} text='{7}' desc='{8}'" -f $cx,$cy,$x1,$y1,$x2,$y2,($flags -join " "),$t,$d)
    }
  }
  foreach ($c in $node.ChildNodes) { Walk $c ($depth + 1) }
}
foreach ($n in $xml.hierarchy.ChildNodes) { Walk $n 0 }
