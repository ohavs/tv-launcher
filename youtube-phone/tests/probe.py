import re, sys
exec(open('tests/smoke.py').read().split('\nfor _ in range(60):  # a phone that has just started')[0])
for _ in range(60):
    if re.search(r'NetworkAgentInfo[^\n]*VALIDATED', shell('dumpsys', 'connectivity')): break
    time.sleep(1)
time.sleep(3)
shell('setprop', 'log.tag.Tube', 'DEBUG'); shell('settings', 'put', 'global', 'hide_error_dialogs', '1'); shell('settings', 'put', 'secure', 'immersive_mode_confirmations', 'confirmed')
print(adb('install', '-r', APK)); shell('settings', 'put', 'system', 'accelerometer_rotation', '0')
playing = lambda s: s['video'] and s['video']['t'] > 2 and not s['video']['paused']
def log(name):
    print('==', name)
    for l in adb('logcat', '-d', '-s', 'Tube').splitlines():
        if 'PROBE' in l: print('   ', l[6:18], l.split('PROBE', 1)[1][:230])
    shell('logcat', '-c'); print('    browse knows:', evaluate('browse', '[location.href, JSON.stringify(window.__left)]'), flush=True)
open_link(VIDEO); s = until('watch', playing, 60); size, density, top, bottom = screen(); middle = str(size[0] // 2)
time.sleep(12)
def round_(name):
    bar = (evaluate('browse', "document.querySelector('ytm-pivot-bar-renderer')?.offsetHeight || 0") or 0) * density
    gap, w = 12 * density, max(size[0] / 2, 196 * density); h = w * 9 / 16
    evaluate('watch', "(document.querySelector('#movie_player').seekTo(100, true), 1)")
    until('watch', lambda s: playing(s) and s['video']['t'] > 101, 15); log(name + ': playing at 100')
    shell('input', 'swipe', middle, str(size[1] // 6), middle, str(size[1] * 3 // 4), '1500'); until('watch', lambda s: s['bare'], 5); time.sleep(1)
    tap(size[0] - gap - 24 * density, bottom - bar - gap - h + 24 * density); time.sleep(3)
    print('   bar', bar, 'watch page now', evaluate('watch', 'location.href')); log(name + ': X')
    evaluate('browse', "(() => { const a = document.createElement('a'); a.href = '/watch?v=dQw4w9WgXcQ'; document.body.append(a); a.click(); a.remove(); return 1; })()")
    s = until('watch', playing, 40); print('   opened again at', s['video'], s['url'], s['player'] and s['player']['status']); log(name + ': opened again')
round_('first')
shell('settings', 'put', 'system', 'font_scale', '1.15'); time.sleep(4); until('watch', playing, 20)
round_('re-created')
