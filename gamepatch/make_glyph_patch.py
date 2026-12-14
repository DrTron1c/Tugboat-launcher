"""
Builds the small code patch that makes Tugboat's Boneventure show Xbox button icons for the
controls the touch HUD and controllers send as keys. The patch is applied on the device to the
player's own copy of the game (Assembly-CSharp.dll); only these few changed bytes are shipped.

UIManager.GetGlyphControllerType (both overloads): the default icon set becomes Xbox (1) instead of
keyboard (0). UIManager.GetGlyphUnicode: every icon set reads the keyboard binding of the action
(no gamepad needs to be seen by the game), and the key is turned into the Xbox button the HUD
sends it from: Space = A, E / X = Y, F / Z = X, 1 = B, Esc = Menu, Q = LB, R = RB,
W A S D = left stick, I J K L = right stick.

Usage: make_glyph_patch.py <Assembly-CSharp.dll> <out.json>
"""
import json, struct, sys
sys.path.insert(0, '/home/claude/tools')
from ildump import Meta

m = Meta(sys.argv[1]); d = m.d

def method(owner, name, nth=0):
    found = []
    for mi in range(1, m.rows[0x06] + 1):
        if m.string(m.row(0x06, mi)['Name']) == name and m.typename(0x02, m.methodowner(mi)) == owner:
            found.append(mi)
    return found[nth]

def code_offset(mi):
    p = m.pe.off(m.row(0x06, mi)['RVA'])
    assert d[p] & 3 == 3, 'expected a fat header'
    flags = struct.unpack_from('<H', d, p)[0]
    assert not flags & 8, 'has exception sections'
    return p + (flags >> 12) * 4, struct.unpack_from('<I', d, p + 4)[0]

patches = []
def patch(off, new):
    patches.append({'offset': off, 'old': d[off:off + len(new)].hex(), 'new': bytes(new).hex()})

# 1. default icon set: keyboard -> Xbox
for nth, at in ((0, 0x05), (1, 0x06)):
    c, size = code_offset(method('UIManager', 'GetGlyphControllerType', nth))
    assert d[c + at] == 0x16 and d[c + at + 1] == 0x0a, 'ldc.i4.0; stloc.0 expected'
    patch(c + at, [0x17])

# 2. GetGlyphUnicode
gu = method('UIManager', 'GetGlyphUnicode')
c, size = code_offset(gu)
assert size == 0x2a3
expect = {0x07: '435d010000', 0x89: '110416316a', 0x161: '110828460100062a', 0x29d: '72c10b00702a'}
for at, hexs in expect.items():
    assert d[c + at:c + at + len(hexs) // 2].hex() == hexs, (hex(at), d[c + at:c + at + 8].hex())
call_role = struct.unpack_from('<I', d, c + 0x298)[0]     # GetGlyphUnicodeController(int, string)
assert m.token(call_role).endswith('GetGlyphUnicodeController')

# 2a. Xbox / PlayStation icon sets use the keyboard branch too (ble.un IL_0169 -> IL_0011)
patch(c + 0x08, struct.pack('<i', 0x11 - 0x0c))
# 2b. keyboard branch: the key binding first, not the mouse one (ldloc.s 4 -> ldc.i4.0; nop)
patch(c + 0x89, [0x16, 0x00])
# 2c. instead of the keyboard icon, go to the key -> Xbox button table at IL_0169
patch(c + 0x161, [0x38] + list(struct.pack('<i', 0x169 - 0x166)) + [0x00, 0x00, 0x00])

# 2d. the table, over the old joystick branch (IL_0169..IL_029c); key code is in local 8
tokens = {}
cc = None
for mi in range(1, m.rows[0x06] + 1):
    if m.string(m.row(0x06, mi)['Name']) == '.cctor' and m.typename(0x02, m.methodowner(mi)) == 'RewiredActionToUnicodeConversion':
        cc = mi
cs, csize = code_offset(cc)
i = 0
while i < csize:
    if d[cs + i] == 0x72:
        t = struct.unpack_from('<I', d, cs + i + 1)[0]; tokens[m.userstring(t & 0xFFFFFF)] = t; i += 5
    else: i += 1

groups = [('gamepad/a', [32]), ('gamepad/y', [101, 120]), ('gamepad/x', [102, 122]), ('gamepad/b', [49]),
          ('gamepad/start', [27]), ('gamepad/lb', [113]), ('gamepad/rb', [114]),
          ('stick1/y', [119, 115]), ('stick1/x', [97, 100]), ('stick2/y', [105, 107]), ('stick2/x', [106, 108])]
base = 0x169
code = bytearray()
fix_common = []   # positions of br COMMON operands
pending = []      # beq.s operands to point at the role block once its position is known
for role, keys in groups:
    for k in keys[:-1]:
        code += bytes([0x11, 0x08, 0x1f, k, 0x2e, 0x00])         # ldloc.s 8; ldc.i4.s k; beq.s role
        pending.append(len(code) - 1)
    code += bytes([0x11, 0x08, 0x1f, keys[-1], 0x33, 0x0a])     # bne.un.s over the role block (10 bytes)
    role_at = len(code)
    for pos in pending:
        code[pos] = role_at - (pos + 1)
    pending.clear()
    code += bytes([0x72]) + struct.pack('<I', tokens[role])      # ldstr role
    code += bytes([0x38, 0, 0, 0, 0]); fix_common.append(len(code) - 4)   # br COMMON
# unknown key: '???'
code += bytes([0x38]) + struct.pack('<i', 0x29d - (base + len(code) + 5))
common = len(code)
for pos in fix_common:
    struct.pack_into('<i', code, pos, common - (pos + 4))
code += bytes([0x13, 0x0f, 0x03, 0x11, 0x0f, 0x28]) + struct.pack('<I', call_role) + bytes([0x2a])
room = 0x29d - base
assert len(code) <= room, (len(code), room)
code += bytes(room - len(code))   # nops up to IL_029d
patch(c + base, code)

# Only the new bytes are kept; the game file is recognised by its SHA-256 (before and after), so
# none of the game's own code is copied into the app.
import hashlib
patched = bytearray(d)
for x in patches:
    nb = bytes.fromhex(x['new']); patched[x['offset']:x['offset'] + len(nb)] = nb
out = {'file': 'Tugboat64_Data/Managed/Assembly-CSharp.dll', 'size': len(d),
       'sha256': hashlib.sha256(d).hexdigest(), 'patchedSha256': hashlib.sha256(bytes(patched)).hexdigest(),
       'patches': [{'offset': x['offset'], 'new': x['new']} for x in patches]}
json.dump(out, open(sys.argv[2], 'w'), indent=1)
print(len(patches), 'patches; table', common + 11, 'of', room, 'bytes')
