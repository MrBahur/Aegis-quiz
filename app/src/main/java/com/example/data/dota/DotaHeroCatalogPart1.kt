package com.example.data.dota

internal data class HeroSeed(
    val id: String,
    val name: String,
    val title: String,
    val attribute: HeroAttribute,
    val lines: List<String>
)

internal val dotaHeroSeedsPart1: List<HeroSeed> = listOf(
    HeroSeed(
        "abaddon", "Abaddon", "Lord of Avernus", HeroAttribute.UNIVERSAL,
        listOf(
            "From the Font of Avernus, I come.",
            "The fog of war is no match for the mist of fate.",
            "My blade is tempered in the black mist."
        )
    ),
    HeroSeed(
        "alchemist", "Alchemist", "Razzil Darkbrew", HeroAttribute.STRENGTH,
        listOf(
            "Better living through alchemy!",
            "That was genius! Pure, unadulterated genius!",
            "We got a whole lot of chemistry between us!"
        )
    ),
    HeroSeed(
        "ancient_apparition", "Ancient Apparition", "Kaldr", HeroAttribute.INTELLIGENCE,
        listOf(
            "Time freezes over at my command.",
            "Cold as the heat death of the universe.",
            "I am too old for this, and yet I remain eternal."
        )
    ),
    HeroSeed(
        "antimage", "Anti-Mage", "Magina", HeroAttribute.AGILITY,
        listOf(
            "Magic is an abomination.",
            "The magic ends here.",
            "Magic thyself out of that!"
        )
    ),
    HeroSeed(
        "arc_warden", "Arc Warden", "Zet", HeroAttribute.AGILITY,
        listOf(
            "The Self is fractured no longer.",
            "You will just have to accept this, and move on.",
            "Discord must be quelled; unity restored."
        )
    ),
    HeroSeed(
        "axe", "Axe", "Mogul Khan", HeroAttribute.STRENGTH,
        listOf(
            "I said good day, sir!",
            "Axe brings the axe!",
            "You get nothing! Good day, sir!"
        )
    ),
    HeroSeed(
        "bane", "Bane", "Atropos", HeroAttribute.UNIVERSAL,
        listOf(
            "Blink dagger—really? What a nightmare.",
            "Sweet dreams, my little prey.",
            "I am the terror that wakes you in the dark."
        )
    ),
    HeroSeed(
        "batrider", "Batrider", "Jinzakk", HeroAttribute.UNIVERSAL,
        listOf(
            "Oh yeah, riding high!",
            "Nothing beats the smell of napalm at dawn.",
            "Lassoed and ready to roast!"
        )
    ),
    HeroSeed(
        "beastmaster", "Beastmaster", "Karroch", HeroAttribute.UNIVERSAL,
        listOf(
            "The wild answers my call.",
            "Hawk to the skies, boar to the hunt!",
            "Hear the roar of the untamed!"
        )
    ),
    HeroSeed(
        "bloodseeker", "Bloodseeker", "Strygwyr", HeroAttribute.AGILITY,
        listOf(
            "Do not run! You will only die tired.",
            "The Flayed Twins demand crimson tribute.",
            "I smell fear, and I smell blood."
        )
    ),
    HeroSeed(
        "bounty_hunter", "Bounty Hunter", "Gondar", HeroAttribute.AGILITY,
        listOf(
            "Nothing personal, it is just business.",
            "Track them down, claim the gold.",
            "A contract fulfilled is a purse well earned."
        )
    ),
    HeroSeed(
        "brewmaster", "Brewmaster", "Mangix", HeroAttribute.UNIVERSAL,
        listOf(
            "What kind of pub is this?",
            "Three spirits, one mighty hangover.",
            "Have one on the house!"
        )
    ),
    HeroSeed(
        "bristleback", "Bristleback", "Rigwarl", HeroAttribute.STRENGTH,
        listOf(
            "Right in the quills, mate!",
            "Turn my back on you? Gladly!",
            "Oi, who wants a proper scrap then?"
        )
    ),
    HeroSeed(
        "broodmother", "Broodmother", "Black Arachnia", HeroAttribute.AGILITY,
        listOf(
            "My children are hungry.",
            "Step into my web, little fly.",
            "A mother always protects her brood."
        )
    ),
    HeroSeed(
        "centaur", "Centaur Warrunner", "Bradwarden", HeroAttribute.STRENGTH,
        listOf(
            "Hurts you more than it hurts me!",
            "Feel the thunder of my hooves!",
            "No arena champion can outrun the stampede."
        )
    ),
    HeroSeed(
        "chaos_knight", "Chaos Knight", "Nessaj", HeroAttribute.STRENGTH,
        listOf(
            "Where ride the horsemen, chaos follows.",
            "We are chaos! We are many!",
            "Reality splinters before Armageddon."
        )
    ),
    HeroSeed(
        "chen", "Chen", "Holy Knight", HeroAttribute.UNIVERSAL,
        listOf(
            "All creatures serve the faithful.",
            "By the grace of Obelis, be converted.",
            "The hand of judgment falls upon the wicked."
        )
    ),
    HeroSeed(
        "clinkz", "Clinkz", "Bone Fletcher", HeroAttribute.AGILITY,
        listOf(
            "Better to run than curse the road.",
            "Fire and bone, swift as the wind.",
            "A burning arrow waits in the shadows."
        )
    ),
    HeroSeed(
        "clockwerk", "Clockwerk", "Rattletrap", HeroAttribute.UNIVERSAL,
        listOf(
            "Tin man, reporting for duty!",
            "Cogs locked, rockets armed, let us rumble!",
            "I am a can of whoop-ass!"
        )
    ),
    HeroSeed(
        "crystal_maiden", "Crystal Maiden", "Rylai", HeroAttribute.INTELLIGENCE,
        listOf(
            "Swift as the wolves of Icewrack!",
            "It just keeps getting better!",
            "Winter has come to the battlefield."
        )
    ),
    HeroSeed(
        "dark_seer", "Dark Seer", "Ish'kafel", HeroAttribute.UNIVERSAL,
        listOf(
            "Your life, much like your head, lacked a point.",
            "A brilliant mind sees through every wall.",
            "Vacuum pulls the foolish straight to their doom."
        )
    ),
    HeroSeed(
        "dark_willow", "Dark Willow", "Mireska Sunbreeze", HeroAttribute.UNIVERSAL,
        listOf(
            "Jex! Did you see that?",
            "Biggest oversight in the fae realm.",
            "Never make a deal with a faerie."
        )
    ),
    HeroSeed(
        "dawnbreaker", "Dawnbreaker", "Valora", HeroAttribute.STRENGTH,
        listOf(
            "By the light of the first star, I strike!",
            "My hammer remembers the dawn of creation.",
            "Night falls, yet the solar guardian endures."
        )
    ),
    HeroSeed(
        "dazzle", "Dazzle", "Shadow Priest", HeroAttribute.UNIVERSAL,
        listOf(
            "Zzap! Right back from the brink!",
            "Not yet—your grave can wait!",
            "The Nothl Realm twists light into shadow."
        )
    ),
    HeroSeed(
        "death_prophet", "Death Prophet", "Krobelus", HeroAttribute.INTELLIGENCE,
        listOf(
            "Oh, my beautiful sisters, come forth!",
            "I have seen the other side, and it keeps sending me back.",
            "Exorcism awaits all who stand before me."
        )
    ),
    HeroSeed(
        "disruptor", "Disruptor", "Stormcrafter", HeroAttribute.INTELLIGENCE,
        listOf(
            "They are trying to kill me!",
            "Glimpse back to where you began!",
            "Static storm gathers over the Red Mist."
        )
    ),
    HeroSeed(
        "doom", "Doom", "Lucifer", HeroAttribute.STRENGTH,
        listOf(
            "You are doomed!",
            "Mess with the bull, you get the horns of hell.",
            "Hellfire claims every mortal soul."
        )
    ),
    HeroSeed(
        "dragon_knight", "Dragon Knight", "Davion", HeroAttribute.STRENGTH,
        listOf(
            "Never make a deal with a dragon unless you are prepared to keep your end.",
            "By sword and flame, I hold the line.",
            "The blood of Slyrak burns within me."
        )
    ),
    HeroSeed(
        "drow_ranger", "Drow Ranger", "Traxex", HeroAttribute.AGILITY,
        listOf(
            "Now that you are dead, I find it easy to respect you.",
            "Silence falls with a frost-tipped arrow.",
            "Keep your distance, or pay the price."
        )
    ),
    HeroSeed(
        "earth_spirit", "Earth Spirit", "Kaolin", HeroAttribute.STRENGTH,
        listOf(
            "Through stone and tremor, balance is forged.",
            "A remnant placed is a battle already won.",
            "Wait for it—rock solid execution."
        )
    ),
    HeroSeed(
        "earthshaker", "Earthshaker", "Raigor Stonehoof", HeroAttribute.STRENGTH,
        listOf(
            "There may be many earths, but there is only one Earthshaker.",
            "Chaos dunk!",
            "Slammin'!"
        )
    ),
    HeroSeed(
        "elder_titan", "Elder Titan", "Worldsmith", HeroAttribute.STRENGTH,
        listOf(
            "Get off my lawn!",
            "I forged this world, and I can split it apart.",
            "My astral spirit remembers the Great Schism."
        )
    ),
    HeroSeed(
        "ember_spirit", "Ember Spirit", "Xin", HeroAttribute.AGILITY,
        listOf(
            "Balance in all things.",
            "Four words is plenty.",
            "Through fire, the spirit is tempered."
        )
    ),
    HeroSeed(
        "enchantress", "Enchantress", "Aiushtha", HeroAttribute.INTELLIGENCE,
        listOf(
            "Sproink!",
            "Do not be mad! I love winning!",
            "You know what I love? Everything!"
        )
    ),
    HeroSeed(
        "enigma", "Enigma", "Fundamental of Gravity", HeroAttribute.UNIVERSAL,
        listOf(
            "If light cannot escape me, what hope have you?",
            "Stare into the abyss, and watch it pull you in.",
            "Gravity bends all worlds to silence."
        )
    ),
    HeroSeed(
        "faceless_void", "Faceless Void", "Darkterror", HeroAttribute.AGILITY,
        listOf(
            "I have no face, yet I see your end clearly.",
            "Time stops inside the Chronosphere.",
            "From a place beyond time, and time beyond counting."
        )
    ),
    HeroSeed(
        "grimstroke", "Grimstroke", "Inkbound Master", HeroAttribute.INTELLIGENCE,
        listOf(
            "Know your place, painted in black ink.",
            "A masterpiece requires a little blood on the canvas.",
            "Two souls bound by a single brushstroke."
        )
    ),
    HeroSeed(
        "gyrocopter", "Gyrocopter", "Aurel", HeroAttribute.AGILITY,
        listOf(
            "I am too old for this nonsense! Fire the rockets!",
            "Call down the barrage—watch the skies!",
            "Holy mother of invention, it actually flies!"
        )
    ),
    HeroSeed(
        "hoodwink", "Hoodwink", "Tomokan Outlaw", HeroAttribute.AGILITY,
        listOf(
            "Proper skux, that shot!",
            "Tied to a tree? Classic mistake, mate.",
            "Catch me in the canopy if you can!"
        )
    ),
    HeroSeed(
        "huskar", "Huskar", "Sacred Warrior", HeroAttribute.STRENGTH,
        listOf(
            "Another life offered to the Nothl gods.",
            "The closer I come to death, the faster my spears fly.",
            "Pain is merely fuel for the sacred flame."
        )
    ),
    HeroSeed(
        "invoker", "Invoker", "Carl", HeroAttribute.UNIVERSAL,
        listOf(
            "One of my favorites!",
            "I am a beacon of knowledge blazing out across a black sea of ignorance!",
            "Behold the meatball of pure arcane mastery!"
        )
    ),
    HeroSeed(
        "io", "Io", "Wisp", HeroAttribute.UNIVERSAL,
        listOf(
            "*Harmonic chime of tethered starlight*",
            "*Resonant pulse echoing across the planes*",
            "*Triumphant crystalline trill*"
        )
    ),
    HeroSeed(
        "jakiro", "Jakiro", "Twin Head Dragon", HeroAttribute.INTELLIGENCE,
        listOf(
            "Fire and ice—twice the ruin.",
            "Burn them down, then freeze the ashes.",
            "Two heads really are deadlier than one."
        )
    ),
    HeroSeed(
        "juggernaut", "Juggernaut", "Yurnero", HeroAttribute.AGILITY,
        listOf(
            "There is a fine line between bravery and stupidity.",
            "I am the Juggernaut!",
            "My blade dances faster than the eye can follow."
        )
    ),
    HeroSeed(
        "keeper_of_the_light", "Keeper of the Light", "Ezalor", HeroAttribute.INTELLIGENCE,
        listOf(
            "Do not run from the light!",
            "Illuminate the path, old friend.",
            "I may be ancient, yet my steed outruns them all."
        )
    ),
    HeroSeed(
        "kez", "Kez", "Kazurai Flightless", HeroAttribute.AGILITY,
        listOf(
            "No wings needed when your blades move this fast!",
            "Sai or katana—either way, you are in trouble.",
            "The Kazurai never back down from a duel."
        )
    ),
    HeroSeed(
        "kunkka", "Kunkka", "Admiral of the Claddish Navy", HeroAttribute.STRENGTH,
        listOf(
            "Step lively now, your Admiral is on board!",
            "Now that was a fail boat!",
            "You set sail for fail!"
        )
    ),
    HeroSeed(
        "legion_commander", "Legion Commander", "Tresdin", HeroAttribute.STRENGTH,
        listOf(
            "Fight me!",
            "Never trust a demon, or a coward.",
            "A duel to the death settles every argument."
        )
    ),
    HeroSeed(
        "leshrac", "Leshrac", "Tormented Soul", HeroAttribute.INTELLIGENCE,
        listOf(
            "A thousand of your kind have fallen before me.",
            "Imbalance demands it!",
            "All things must burn to reveal the truth."
        )
    ),
    HeroSeed(
        "lich", "Lich", "Ethreain", HeroAttribute.INTELLIGENCE,
        listOf(
            "Lich gonna have your mana!",
            "Watch your step, it is six feet down.",
            "Chain Frost bounces best among friends."
        )
    ),
    HeroSeed(
        "lifestealer", "Lifestealer", "N'aix", HeroAttribute.STRENGTH,
        listOf(
            "Master commands, we obey… and feast!",
            "The rage inside breaks every chain.",
            "Fresh host, warm blood!"
        )
    ),
    HeroSeed(
        "lina", "Lina", "Slayer", HeroAttribute.INTELLIGENCE,
        listOf(
            "Come to mama—it is about to get hot!",
            "That was hot!",
            "Burn baby, burn!"
        )
    ),
    HeroSeed(
        "lion", "Lion", "Demon Witch", HeroAttribute.INTELLIGENCE,
        listOf(
            "I have been to hell and back, and back to hell… and back!",
            "Finger of Death—point and erase.",
            "You thought you could cross the Demon Witch?"
        )
    ),
    HeroSeed(
        "lone_druid", "Lone Druid", "Sylla", HeroAttribute.UNIVERSAL,
        listOf(
            "Spirit Bear, tear them limb from limb!",
            "The Bear Clan remembers every oath.",
            "Two claws, one ancient duty."
        )
    ),
    HeroSeed(
        "luna", "Luna", "Moon Rider", HeroAttribute.AGILITY,
        listOf(
            "For Selemene and the Dark Moon!",
            "Nova, my faithful mount, charge!",
            "Selling mayonnaise? No—Selemene!"
        )
    ),
    HeroSeed(
        "lycan", "Lycan", "Banehallow", HeroAttribute.UNIVERSAL,
        listOf(
            "Wolves need no armor.",
            "The pack hunts together at midnight.",
            "Run while you still have legs!"
        )
    ),
    HeroSeed(
        "magnus", "Magnus", "Magnoceros", HeroAttribute.UNIVERSAL,
        listOf(
            "Horn first, questions never!",
            "All of you, right here—Reverse Polarity!",
            "Skewer through the whole formation!"
        )
    ),
    HeroSeed(
        "marci", "Marci", "Loyal Companion", HeroAttribute.UNIVERSAL,
        listOf(
            "*Confident battle whistle*",
            "*Sharp rallying whistle before the strike*",
            "*Cheerful victory whistle*"
        )
    ),
    HeroSeed(
        "mars", "Mars", "First Son of Heaven", HeroAttribute.STRENGTH,
        listOf(
            "Welcome to my Arena of Blood!",
            "This is Dota!",
            "Da da da da-da! Victory belongs to the god of war!"
        )
    ),
    HeroSeed(
        "medusa", "Medusa", "Gorgon", HeroAttribute.AGILITY,
        listOf(
            "Look into my eyes and turn to stone.",
            "Power is the only beauty worth keeping.",
            "A serpent never forgets a betrayal."
        )
    ),
    HeroSeed(
        "meepo", "Meepo", "Geomancer", HeroAttribute.AGILITY,
        listOf(
            "Hey, how ya doin'?!",
            "Meepo! More Meepos! Always more Meepos!",
            "Nothing a shovel and four brothers cannot fix."
        )
    ),
    HeroSeed(
        "mirana", "Mirana", "Princess of the Moon", HeroAttribute.UNIVERSAL,
        listOf(
            "It was not luck, but skill!",
            "Sagan, leap into the moonlight!",
            "A sacred arrow finds its mark from afar."
        )
    ),
    HeroSeed(
        "monkey_king", "Monkey King", "Sun Wukong", HeroAttribute.AGILITY,
        listOf(
            "I do not need a crown to know I am king.",
            "Did you really think that tree was harmless?",
            "Seventy-two transformations and you still fell for a branch!"
        )
    )
)
