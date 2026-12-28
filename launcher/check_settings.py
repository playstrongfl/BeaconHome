"""
Stops the build when an update would lose what people have set: a saved setting that the code no longer reads, or reads as
another type; a streaming service that is gone (its place in the row with it); another app id; or another signing key
(Android refuses that one as an update, and removing Lume first takes every setting along). settings.txt lists them all.
"""
import glob, hashlib, os, re, sys

here = os.path.dirname(os.path.abspath(__file__))

def read(f):
    return open(os.path.join(here, f), encoding='utf-8').read()

src = {os.path.basename(f)[:-5]: read(f) for f in glob.glob(os.path.join(here, 'src/com/beacon/home/*.java'))}
del src['SettingsCopy']   # reads a few only to note them in the log

# names kept in constants, as in: static final String P_FAV = "guide_fav";
const = {}
for cls, s in src.items():
    for line in re.findall(r'static final String ([^;]+);', s):
        for c, value in re.findall(r'(\w+)\s*=\s*"([^"]*)"', line):
            const[cls, c] = value

def name(cls, expr):
    """The setting behind "theme", U.P_NAME or "hide_" + pkg (that one as hide_*); None when only the running app knows."""
    first, plus, _ = re.sub(r'\s', '', expr).partition('+')
    if first[0] == '"':
        n = first[1:-1]
    else:
        n = const.get(tuple(first.split('.')[-2:]) if '.' in first else (cls, first))
    return n + '*' if n and plus else n

# every setting the code reads, with the type it reads it as (and any other type it writes it as)
key = r'("[^"]*"|[A-Za-z_][\w.]*)((?:\s*\+\s*(?:"[^"]*"|[\w.()]+))*)'
types = {}
for how in ('get', 'put'):
    for cls, s in src.items():
        for t, expr, plus in re.findall(how + r'(StringSet|String|Int|Long|Float|Boolean)\(\s*' + key + r'\s*,', s):
            n = name(cls, expr + plus)
            if n and (how == 'get' or n in types):
                types.setdefault(n, set()).add(t)

prefs = src['ProfilePrefs']
follows = [name('ProfilePrefs', e) for e in re.search(r'PERSONAL =.*?asList\((.*?)\)\)\);', prefs, re.S).group(1).split(',')]
keystore = os.path.join(here, os.environ.get('KEYSTORE') or 'kit.keystore')

now = {'setting %s %s%s' % (n, '/'.join(sorted(types[n])), ' profile' if n in follows else '') for n in types}
now |= {'service ' + n for n in re.findall(r'new Service\("(\w+)"', src['Streaming'])}
now |= {'file ' + (a or const['ProfilePrefs', b]) for a, b in re.findall(r'SettingsCopy\.open\(app, (?:"(\w+)"|(\w+))', prefs)}
now |= {'app ' + re.search(r'package="([\w.]+)"', read('AndroidManifest.xml')).group(1)}
now |= {'key ' + hashlib.sha256(open(keystore, 'rb').read()).hexdigest() if os.path.exists(keystore) else 'key missing'}

listed = {' '.join(line.split()) for line in read('settings.txt').splitlines() if line.strip() and line[0] != '#'}

lost, new = sorted(listed - now), sorted(now - listed)
if lost:
    print('This update would reset these on every TV. Bring them back, or have Lume carry the old value over first:')
    print('\n'.join(lost))
if new:
    print('New: add these lines to launcher/settings.txt, so they are looked after from now on:')
    print('\n'.join(new))
if lost or new:
    sys.exit(1)
print('settings: all', len(listed), 'still there')
