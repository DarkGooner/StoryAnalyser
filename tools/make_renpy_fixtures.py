#!/usr/bin/env python3
"""Generates the small binary Ren'Py fixtures used by :parser:renpy unit tests.

Ren'Py itself is not needed: minimal stand-ins for renpy.ast classes are registered under the
real module names so the pickles reference `renpy.ast.Say` etc. exactly like real .rpyc files.

    python3 tools/make_renpy_fixtures.py parser/renpy/src/test/resources/renpy
"""
import os, pickle, struct, sys, types, zlib

def module(name):
    m = types.ModuleType(name)
    sys.modules[name] = m
    return m

sys.modules.setdefault("renpy", module("renpy"))
ast = module("renpy.ast")
rev = module("renpy.revertable")

class Node(object):
    __slots__ = ["filename", "linenumber", "name", "next"]
    def __init__(self, _ln, **kw):
        self.filename = "game/script.rpy"
        self.linenumber = _ln
        self.name = ("game/script.rpy", 0, _ln)
        self.next = None
        for k, v in kw.items():
            setattr(self, k, v)
    def __getstate__(self):  # Ren'Py's Node pickles slots as (None, dict)
        d = {}
        for cls in type(self).__mro__:
            for s in getattr(cls, "__slots__", ()):
                if hasattr(self, s):
                    d[s] = getattr(self, s)
        return (None, d)

def node_class(name, slots):
    cls = type(name, (Node,), {"__slots__": slots})
    cls.__module__ = "renpy.ast"
    cls.__qualname__ = name
    setattr(ast, name, cls)
    return cls

class PyExpr(str):
    __slots__ = ["filename", "linenumber", "py"]
    def __new__(cls, s, filename, linenumber, py=3):
        self = str.__new__(cls, s)
        self.filename = filename; self.linenumber = linenumber; self.py = py
        return self
    def __getnewargs__(self):
        return (str(self), self.filename, self.linenumber, self.py)
PyExpr.__module__ = "renpy.ast"; PyExpr.__qualname__ = "PyExpr"; ast.PyExpr = PyExpr

class PyCode(object):
    __slots__ = ["source", "location", "mode", "bytecode", "hash", "py"]
    def __init__(self, source, line):
        self.source = PyExpr(source, "game/script.rpy", line)
        self.location = ("game/script.rpy", line, 0)
        self.mode = "exec"; self.py = 3
    def __getstate__(self):
        return (1, self.source, self.location, self.mode, self.py)
PyCode.__module__ = "renpy.ast"; PyCode.__qualname__ = "PyCode"; ast.PyCode = PyCode

class RevertableList(list):
    pass
RevertableList.__module__ = "renpy.revertable"; RevertableList.__qualname__ = "RevertableList"; rev.RevertableList = RevertableList

Say = node_class("Say", ["who", "what", "with_", "interact", "attributes", "temporary_attributes", "arguments", "identifier", "explicit_identifier"])
Label = node_class("Label", ["block", "parameters", "hide"])
Menu = node_class("Menu", ["items", "set", "with_", "has_caption", "arguments", "item_arguments"])
If = node_class("If", ["entries"])
While = node_class("While", ["condition", "block"])
Jump = node_class("Jump", ["target", "expression"])
Call = node_class("Call", ["label", "arguments", "expression"])
Return = node_class("Return", ["expression"])
Scene = node_class("Scene", ["imspec", "layer", "atl"])
Show = node_class("Show", ["imspec", "atl"])
With = node_class("With", ["expr", "paired"])
Python = node_class("Python", ["hide", "code", "store"])
Init = node_class("Init", ["block", "priority"])
Define = node_class("Define", ["varname", "code", "store", "operator", "index"])
Image = node_class("Image", ["imgname", "code", "atl"])
Translate = node_class("Translate", ["identifier", "language", "block", "after"])
EndTranslate = node_class("EndTranslate", [])
UserStatement = node_class("UserStatement", ["line", "parsed", "block"])

def E(s, line=0): return PyExpr(s, "game/script.rpy", line)

def say(line, who, what, attrs=None):
    return Say(line, who=who, what=what, with_=None, interact=True, attributes=attrs,
               temporary_attributes=None, arguments=None, identifier=None, explicit_identifier=False)

def tl(line, node):  # Ren'Py wraps every say in a Translate(None) block
    return [Translate(line, identifier="start_abc%d" % line, language=None, block=[node], after=None),
            EndTranslate(line)]

def script_statements():
    init = Init(1, priority=0, block=[
        Define(1, varname="e", code=PyCode('Character("Eileen", image="eileen", color="#c8ffc8")', 1), store="store", operator="=", index=None),
        Define(2, varname="mc", code=PyCode('Character("[player_name]")', 2), store="store", operator="=", index=None),
        Image(3, imgname=("side", "eileen", "happy"), code=PyCode('"side_eileen_happy.png"', 3), atl=None),
        Python(4, hide=False, store="store", code=PyCode('l = Character(_("Lucy"), image="lucy")\nx = 1', 4)),
    ])
    menu = Menu(20, items=[
        ("Where should we go?", "True", None),
        ("To the park", "True", RevertableList([say(22, "e", "The park it is!"), Jump(23, target="park", expression=False)])),
        ("Home {i}please{/i}", E("affection > 2"), [say(25, "mc", "Let's go home.")]),
    ], set=None, with_=None, has_caption=True, arguments=None, item_arguments=[None, None, None])
    start = Label(10, name="start", parameters=None, hide=False, block=
        [Scene(11, imspec=(("bg", "room"), None, None, [], None, None, []), layer=None, atl=None),
         Show(12, imspec=(("eileen", "happy"), None, None, [], None, None, []), atl=None),
         With(12, expr="dissolve", paired=None)]
        + tl(13, say(13, "e", "Hello, {b}world{/b}!", ("happy",)))
        + tl(14, say(14, None, "It was a quiet morning."))
        + tl(15, say(15, '"Stranger"', "Who goes there?"))
        + [Python(16, hide=False, store="store", code=PyCode("affection += 1", 16)),
           UserStatement(17, line="play music \"theme.ogg\"", parsed=None, block=[]),
           menu])
    home = Label(30, name="home", parameters=None, hide=False, block=[
        If(31, entries=[
            (E("affection > 5"), [say(32, "e", "I love you.")]),
            (E("affection > 2"), [say(34, "e", "I like you.")]),
            (E("True"), [say(36, "e", "Goodbye.")]),
        ]),
        Call(37, label="ending", arguments=None, expression=False),
        Return(38, expression=None),
    ])
    return [init, start, home]

def rpc2(stmts, protocol=2):
    data = zlib.compress(pickle.dumps(({"version": 5003000, "key": "unlocked"}, stmts), protocol))
    header = b"RENPY RPC2"
    table_len = 12 * 2 + 12
    start = len(header) + table_len
    table = struct.pack("<III", 1, start, len(data)) + struct.pack("<III", 2, start + len(data), 0) + struct.pack("<III", 0, 0, 0)
    return header + table + data

def legacy(stmts, protocol=5):
    return zlib.compress(pickle.dumps(({"version": 1}, stmts), protocol))

def rpa(files, version="3.0", key=0x42424242):
    body = b""
    offset_base = 34 if version == "3.0" else (25 if version == "2.0" else 43)
    index = {}
    for name, data in files:
        off = offset_base + len(body)
        body += data
        if version == "2.0":
            index[name] = [(off, len(data))]
        else:
            index[name] = [(off ^ key, len(data) ^ key, b"")]
    idx = zlib.compress(pickle.dumps(index, 2))
    index_off = offset_base + len(body)
    if version == "3.0":
        head = b"RPA-3.0 %016x %08x\n" % (index_off, key)
    elif version == "3.2":
        head = b"RPA-3.2 %016x %08x %08x\n" % (index_off, 0, key)
    else:
        head = b"RPA-2.0 %016x\n" % index_off
    assert len(head) == offset_base, (version, len(head))
    return head + body + idx

CHAPTER_RPY = b'''label park:
    scene bg park with fade
    l "You came!"
    jump ending

label ending:
    "THE END"
    return
'''
PNG = bytes.fromhex("89504e470d0a1a0a0000000d4948445200000001000000010806000000"
                    "1f15c4890000000d49444154789c6360000002000154a24f5d0000000049454e44ae426082")

if __name__ == "__main__":
    out = sys.argv[1] if len(sys.argv) > 1 else "."
    os.makedirs(out, exist_ok=True)
    stmts = script_statements()
    with open(os.path.join(out, "script.rpyc"), "wb") as f: f.write(rpc2(stmts))
    small = [Label(1, name="legacy_start", parameters=None, hide=False,
                   block=[say(2, "e", "Old format ❤"), Return(3, expression=None)])]
    with open(os.path.join(out, "legacy.rpyc"), "wb") as f: f.write(legacy(small))
    with open(os.path.join(out, "archive.rpa"), "wb") as f:
        f.write(rpa([("chapter.rpy", CHAPTER_RPY), ("script.rpyc", rpc2(stmts)),
                     ("images/side lucy.png", PNG), ("audio/theme.ogg", b"OggS" + b"\0" * 64)]))
    with open(os.path.join(out, "archive32.rpa"), "wb") as f:
        f.write(rpa([("chapter.rpy", CHAPTER_RPY)], version="3.2", key=0x1234ABCD))
    with open(os.path.join(out, "archive2.rpa"), "wb") as f:
        f.write(rpa([("chapter.rpy", CHAPTER_RPY)], version="2.0"))
    print("fixtures written to", out)
