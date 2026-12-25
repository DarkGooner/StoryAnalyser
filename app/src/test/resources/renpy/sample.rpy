# Sample Ren'Py script exercising the statements the parser understands.

define e = Character("Eileen", image="eileen", color="#c8ffc8")
define s = Character(_("Sylvie"),
                     image="sylvie",   # multi-line call
                     who_color="#ffaaaa")
define mc = Character("[player_name]")
define narrator = Character(None, kind=nvl)
define config.default_music_volume = 0.5

image side eileen happy = "images/side_eileen_happy.png"
image bg park:
    "bg_park_day.jpg"
    pause 1.0

init python:
    l = Character("Lucy", image="lucy")
    renpy.image("lucy smile", "lucy_smile.png")

screen say(who, what):
    text what id "what"

label start:
    scene bg room with fade
    show eileen happy at left
    e happy "Hello, {b}world{/b}!"  # trailing comment
    "It was a quiet morning."
    "Stranger" "Who goes there?"
    e @ sad "This line uses a temporary attribute."
    extend " And this extends it."
    s "A string that
       spans two lines."
    e """
      Triple quoted first paragraph.

      Second paragraph.
      """
    $ sylvie_love += 1
    play music "theme.ogg"
    voice "e_001.ogg"

    menu choice_one:
        "Where should we go?"
        "To the park":
            e "The park it is!"
            jump .park_scene
        "Home" if sylvie_love > 2:
            s "Let's go home."
            call home from _call_home
        "Stay \"here\"":
            pass

label .park_scene:
    scene bg park
    "The park is lovely."
    if sylvie_love > 5:
        s "I love you."
    elif sylvie_love > 2:
        s "I like you."
    else:
        s "Goodbye."
    while False:
        "never"
    jump expression "end" + "ing"

label home(mood="calm"):
    l "Welcome home."
    call screen inventory
    return

label ending:
    centered "THE END"
    return
