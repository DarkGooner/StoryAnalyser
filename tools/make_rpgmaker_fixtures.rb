#!/usr/bin/env ruby
# Generates RPG Maker XP / VX Ace fixtures for :parser:rpgmaker tests using real Marshal.dump
# and the RGSSAD v1 / v3 encryption schemes.
#
#   ruby tools/make_rpgmaker_fixtures.rb parser/rpgmaker/src/test/resources/rpgmaker
require 'fileutils'

module RPG
  class Table
    def initialize(x, y = 1, z = 1); @x, @y, @z = x, y, z; @data = Array.new(x * y * z, 0); end
    def _dump(_level); [3, @x, @y, @z, @x * @y * @z].pack('l5') + @data.pack('s*'); end
  end
  class EventCommand
    def initialize(code, indent, parameters); @code, @indent, @parameters = code, indent, parameters; end
  end
  class Event
    class Page
      def initialize(list); @list = list; @trigger = 0; @move_route = nil; end
    end
    def initialize(id, name, pages); @id, @name, @x, @y, @pages = id, name, 0, 0, pages; end
  end
  class Map
    def initialize(display_name, events)
      @display_name = display_name; @width = 20; @height = 15; @data = Table.new(20, 15, 3); @events = events
    end
  end
  class MapInfo; def initialize(name); @name = name; @parent_id = 0; @order = 1; end; end
  class Actor
    def initialize(id, name, face, idx, nick, desc, battler = "")
      @id, @name, @face_name, @face_index, @nickname, @description, @battler_name = id, name, face, idx, nick, desc, battler
    end
  end
  class System; def initialize(sw, vars); @switches = sw; @variables = vars; @game_title = "Fixture"; end; end
  class CommonEvent; def initialize(id, name, list); @id, @name, @list = id, name, list; end; end
  class Troop
    class Page; def initialize(list); @list = list; end; end
    def initialize(id, name, pages); @id, @name, @pages = id, name, pages; end
  end
end

def c(code, indent, *params) = RPG::EventCommand.new(code, indent, params)

def ace_list(xp: false)
  show = ->(face, idx, indent = 0) { xp ? nil : c(101, indent, face, idx, 0, 2) }
  l = []
  if xp
    l << c(101, 0, "Hello from XP.") << c(401, 0, "Second line.")
    l << c(101, 0, "Alice:") << c(401, 0, "I'm \\c[2]Alice\\c[0].")
  else
    l << show.("Actor1", 0) << c(401, 0, "Hello there!")
    l << show.("", 0) << c(401, 0, "\\n<Mysterious Man>Who are you?")
    l << show.("", 0) << c(401, 0, "Alice:") << c(401, 0, "I'm \\C[2]Alice\\C[0].")
  end
  l << c(102, 0, ["Yes", "No"], 2)
  l << c(402, 0, 0, "Yes") << (xp ? c(101, 1, "Great!") : c(101, 1, "", 0, 0, 2))
  l << c(401, 1, "Great!") unless xp
  l << c(0, 1)
  l << c(402, 0, 1, "No") << c(0, 1) << c(404, 0)
  l << c(111, 0, 1, 5, 0, 3, 1)
  l << (xp ? c(101, 1, "\\N[2] smiles.") : c(101, 1, "", 0, 0, 2))
  l << c(401, 1, "\\N[2] smiles.") unless xp
  l << c(0, 1) << c(411, 0) << c(0, 1) << c(412, 0)
  l << c(122, 0, 5, 5, 1, 0, 1) << c(117, 0, 1) << c(201, 0, 0, 2, 5, 5, 2) << c(0, 0)
  l
end

def data_files(xp:)
  s = ->(str) { xp ? str.dup.force_encoding("ASCII-8BIT") : str }   # Ruby 1.8-style byte strings for XP
  actors = [nil,
            RPG::Actor.new(1, s.("Eric"), xp ? "" : "Actor1", 0, "Hero", "A brave boy.", "Eric_battler"),
            RPG::Actor.new(2, s.("Alice"), xp ? "" : "Actor1", 1, "Mage", "Eric's sister.", "Alice_battler")]
  system = RPG::System.new(["", "Met Alice"], ["", "", "", "", "", "Alice Affection"])
  infos = { 1 => RPG::MapInfo.new("Village"), 2 => RPG::MapInfo.new("Forest") }
  map = RPG::Map.new("Quiet Village", { 1 => RPG::Event.new(1, "Intro", [RPG::Event::Page.new(ace_list(xp: xp))]),
                                        2 => RPG::Event.new(2, "Empty", [RPG::Event::Page.new([c(0, 0)])]) })
  commons = [nil, RPG::CommonEvent.new(1, "Shared talk", [c(101, 0, *(xp ? ["Common event line."] : ["", 0, 0, 2])),
                                                          *(xp ? [] : [c(401, 0, "Common event line.")]), c(0, 0)])]
  troops = [nil, RPG::Troop.new(1, "Slime x2", [RPG::Troop::Page.new([c(101, 0, *(xp ? ["Battle start!"] : ["", 0, 0, 2])),
                                                                       *(xp ? [] : [c(401, 0, "Battle start!")]), c(0, 0)])])]
  { "Actors" => actors, "System" => system, "MapInfos" => infos, "Map001" => map, "CommonEvents" => commons, "Troops" => troops }
end

M32 = 0xFFFFFFFF
def crypt(data, key)
  out = data.b.dup
  out.bytesize.times do |i|
    out.setbyte(i, out.getbyte(i) ^ ((key >> (8 * (i % 4))) & 0xFF))
    key = (key * 7 + 3) & M32 if i % 4 == 3
  end
  out
end

def rgss_v1(files)
  key = 0xDEADCAFE
  adv = -> { key = (key * 7 + 3) & M32 }
  out = "RGSSAD\0\x01".b
  files.each do |name, data|
    n = name.b
    out << [n.bytesize ^ key].pack("V"); adv.()
    n.each_byte { |b| out << ((b ^ (key & 0xFF)).chr); adv.() }
    out << [data.bytesize ^ key].pack("V"); adv.()
    out << crypt(data, key)
  end
  out
end

def rgss_v3(files, seed = 0x1234)
  key = (seed * 9 + 3) & M32
  out = "RGSSAD\0\x03".b + [seed].pack("V")
  index_size = files.sum { |n, _| 16 + n.bytesize } + 16
  offset = out.bytesize + index_size
  body = "".b
  files.each_with_index do |(name, data), i|
    fk = (0xA5A5 + i * 77) & M32
    n = name.b.dup
    n.bytesize.times { |j| n.setbyte(j, n.getbyte(j) ^ ((key >> (8 * (j % 4))) & 0xFF)) }
    out << [(offset + body.bytesize) ^ key, data.bytesize ^ key, fk ^ key, name.bytesize ^ key].pack("V4") << n
    body << crypt(data, fk)
  end
  out << [0 ^ key, 0, 0, 0].pack("V4") << body
end

PNG = ["89504e470d0a1a0a0000000d4948445200000001000000010806000000" \
       "1f15c4890000000d49444154789c6360000002000154a24f5d0000000049454e44ae426082"].pack("H*")

out = ARGV[0] || "."
FileUtils.mkdir_p(out)
ace = data_files(xp: false).map { |k, v| ["Data\\#{k}.rvdata2", Marshal.dump(v)] }
File.binwrite(File.join(out, "Game.rgss3a"), rgss_v3(ace + [["Graphics\\Faces\\Actor1.png", PNG]]))
xp = data_files(xp: true).map { |k, v| ["Data\\#{k}.rxdata", Marshal.dump(v)] }
File.binwrite(File.join(out, "Game.rgssad"), rgss_v1(xp + [["Graphics\\Battlers\\Eric_battler.png", PNG]]))
FileUtils.mkdir_p(File.join(out, "ace_loose"))
ace.each { |n, d| File.binwrite(File.join(out, "ace_loose", n.split("\\").last), d) }
puts "fixtures written to #{out}"
