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
            "Deep I drink from the font of fate.",
            "The fog of war is no match for the mist of fate.",
            "In the mists of time you are but a blur."
        )
    ),
    HeroSeed(
        "alchemist", "Alchemist", "Razzil Darkbrew", HeroAttribute.STRENGTH,
        listOf(
            "Better living through alchemy!",
            "I can't believe I'm seeing this with my own eyes!",
            "Failure is just another kind of success. The wrong kind."
        )
    ),
    HeroSeed(
        "ancient_apparition", "Ancient Apparition", "Kaldr", HeroAttribute.INTELLIGENCE,
        listOf(
            "I waited ages but it was worth it.",
            "Time to break the ice!",
            "I'm too old for this!"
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
            "The Self is no more.",
            "You will just have to accept this, and move on.",
            "Unity must be achieved."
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
            "I've been dreaming of this moment.",
            "Now your nightmare lasts forever!",
            "Some dreams never die! Ahahahahahah!"
        )
    ),
    HeroSeed(
        "batrider", "Batrider", "Jinzakk", HeroAttribute.UNIVERSAL,
        listOf(
            "Aw yeah, off we ride into the sunset.",
            "A message from on high: You're dead!",
            "Ah, that's what I'm talking about!"
        )
    ),
    HeroSeed(
        "beastmaster", "Beastmaster", "Karroch", HeroAttribute.UNIVERSAL,
        listOf(
            "It's not the size of the beast in the fight but…well, actually, size kinda helps.",
            "I'll be creeping while you are sleeping.",
            "Hmm, wish I'd learned how to read."
        )
    ),
    HeroSeed(
        "bloodseeker", "Bloodseeker", "Strygwyr", HeroAttribute.AGILITY,
        listOf(
            "Over the field of battle, the smell of blood rises like a promise.",
            "My drive for blood has found a donor!",
            "I smell blood."
        )
    ),
    HeroSeed(
        "bounty_hunter", "Bounty Hunter", "Gondar", HeroAttribute.AGILITY,
        listOf(
            "Just business, nothing personal.",
            "How many of you do I have to kill?",
            "My allies have earned their keep."
        )
    ),
    HeroSeed(
        "brewmaster", "Brewmaster", "Mangix", HeroAttribute.UNIVERSAL,
        listOf(
            "What kind of pub is this?",
            "What's wrong? Can't hold your liquor?.. Hello?",
            "Ah, I love you guys."
        )
    ),
    HeroSeed(
        "bristleback", "Bristleback", "Rigwarl", HeroAttribute.STRENGTH,
        listOf(
            "Oy, oy, oy, save some of that keg for me, will ya, lads?",
            "Oh, you want some of this… eh?",
            "Ah, now I feel better."
        )
    ),
    HeroSeed(
        "broodmother", "Broodmother", "Black Arachnia", HeroAttribute.AGILITY,
        listOf(
            "I need this like I need another pair of legs.",
            "You're not afraid of spiders, are you?",
            "My palps are all atingle."
        )
    ),
    HeroSeed(
        "centaur", "Centaur Warrunner", "Bradwarden", HeroAttribute.STRENGTH,
        listOf(
            "Hurts you more than it hurts me!",
            "I forgot about the kick on that one.",
            "I shall honor your name."
        )
    ),
    HeroSeed(
        "chaos_knight", "Chaos Knight", "Nessaj", HeroAttribute.STRENGTH,
        listOf(
            "Where ride the horsemen, death shall follow.",
            "I consign you to dust.",
            "You were no match."
        )
    ),
    HeroSeed(
        "chen", "Chen", "Holy Knight", HeroAttribute.UNIVERSAL,
        listOf(
            "A fulfillment of the prophecy.",
            "Can't escape your sins.",
            "What blasphemy is this?"
        )
    ),
    HeroSeed(
        "clinkz", "Clinkz", "Bone Fletcher", HeroAttribute.AGILITY,
        listOf(
            "Better to run than curse the road.",
            "Fire grows hungrier the more it's fed.",
            "I'll burn your body to ashes."
        )
    ),
    HeroSeed(
        "clockwerk", "Clockwerk", "Rattletrap", HeroAttribute.UNIVERSAL,
        listOf(
            "Hard on the outside, but with a soft delicious center.",
            "Bleep bloop, I am a robot. Eh, just kidding.",
            "I am a can of whoop-ass!"
        )
    ),
    HeroSeed(
        "crystal_maiden", "Crystal Maiden", "Rylai", HeroAttribute.INTELLIGENCE,
        listOf(
            "Swift as the wolves of Icewrack!",
            "It just keeps getting better!",
            "Is it cold in here or is it just me?"
        )
    ),
    HeroSeed(
        "dark_seer", "Dark Seer", "Ish'kafel", HeroAttribute.UNIVERSAL,
        listOf(
            "Your life, much like your head, lacked a point.",
            "We are not so different, my enemies and I. Except my brain is much larger.",
            "Oh, you didn't see that coming, did you?"
        )
    ),
    HeroSeed(
        "dark_willow", "Dark Willow", "Mireska Sunbreeze", HeroAttribute.UNIVERSAL,
        listOf(
            "Oh-ho. Don't mind me. Just a wee fairy going about her business.",
            "I don't know what I was expecting.",
            "Are you ready to have some fun?"
        )
    ),
    HeroSeed(
        "dawnbreaker", "Dawnbreaker", "Valora", HeroAttribute.STRENGTH,
        listOf(
            "I bear the light of the first stars!",
            "There are rules about that kind of thing where I come from.",
            "Even at a fraction of my best, I outshine you immeasurably."
        )
    ),
    HeroSeed(
        "dazzle", "Dazzle", "Shadow Priest", HeroAttribute.UNIVERSAL,
        listOf(
            "If killing you is wrong, I don't want to be right.",
            "That was almost a disaster.",
            "Oh, what a beauty!"
        )
    ),
    HeroSeed(
        "death_prophet", "Death Prophet", "Krobelus", HeroAttribute.INTELLIGENCE,
        listOf(
            "Oh come to me, my beautiful ladies.",
            "It did not take a prophet to see that coming.",
            "I died a little just now."
        )
    ),
    HeroSeed(
        "disruptor", "Disruptor", "Stormcrafter", HeroAttribute.INTELLIGENCE,
        listOf(
            "Now that's more like it.",
            "I call down the thunder.",
            "What weathermancery is this?"
        )
    ),
    HeroSeed(
        "doom", "Doom", "Lucifer", HeroAttribute.STRENGTH,
        listOf(
            "You are doomed!",
            "Hemmehm, you were lucky this time.",
            "I gambled, you lost."
        )
    ),
    HeroSeed(
        "dragon_knight", "Dragon Knight", "Davion", HeroAttribute.STRENGTH,
        listOf(
            "Just what I've been waiting for.",
            "You fought and died with honor.",
            "In strength is victory."
        )
    ),
    HeroSeed(
        "drow_ranger", "Drow Ranger", "Traxex", HeroAttribute.AGILITY,
        listOf(
            "Now that you're dead, I find it easy to respect you.",
            "I thought they warned you not to speak with rangers.",
            "You'll have to do better than that!"
        )
    ),
    HeroSeed(
        "earth_spirit", "Earth Spirit", "Kaolin", HeroAttribute.STRENGTH,
        listOf(
            "You are learned in the ways of dying.",
            "Yes, I just did that.",
            "Who dares face me now."
        )
    ),
    HeroSeed(
        "earthshaker", "Earthshaker", "Raigor Stonehoof", HeroAttribute.STRENGTH,
        listOf(
            "It was getting far too crowded.",
            "Chaos dunk!",
            "Slammin'!"
        )
    ),
    HeroSeed(
        "elder_titan", "Elder Titan", "Worldsmith", HeroAttribute.STRENGTH,
        listOf(
            "Get off my lawn!",
            "You must learn respect for your elders.",
            "Now shall the battle turn."
        )
    ),
    HeroSeed(
        "ember_spirit", "Ember Spirit", "Xin", HeroAttribute.AGILITY,
        listOf(
            "Balance in all things.",
            "Four words is plenty.",
            "A flash of inspiration!"
        )
    ),
    HeroSeed(
        "enchantress", "Enchantress", "Aiushtha", HeroAttribute.INTELLIGENCE,
        listOf(
            "Sproink!",
            "Don't be mad.",
            "You know what I love? Everything!"
        )
    ),
    HeroSeed(
        "enigma", "Enigma", "Fundamental of Gravity", HeroAttribute.UNIVERSAL,
        listOf(
            "If light cannot escape me, what hope have you?",
            "Is this real? Am I…real?",
            "Well, this is a paradox."
        )
    ),
    HeroSeed(
        "faceless_void", "Faceless Void", "Darkterror", HeroAttribute.AGILITY,
        listOf(
            "Some things were just not meant to be.",
            "You lose face…and life.",
            "From a place beyond time, and time beyond counting."
        )
    ),
    HeroSeed(
        "grimstroke", "Grimstroke", "Inkbound Master", HeroAttribute.INTELLIGENCE,
        listOf(
            "You die, yet your failure lives on.",
            "These wretched fools have no idea.",
            "You've a mind like a child."
        )
    ),
    HeroSeed(
        "gyrocopter", "Gyrocopter", "Aurel", HeroAttribute.AGILITY,
        listOf(
            "I belong in the sky, and you belong in the ground.",
            "Let's go for a spin!",
            "Got 'er oiled up and loaded!"
        )
    ),
    HeroSeed(
        "hoodwink", "Hoodwink", "Tomokan Outlaw", HeroAttribute.AGILITY,
        listOf(
            "Proper skux.",
            "Did you fall out of the nest as a baby?",
            "Caught ya in your stubbies did we?"
        )
    ),
    HeroSeed(
        "huskar", "Huskar", "Sacred Warrior", HeroAttribute.STRENGTH,
        listOf(
            "You gave all you could give but it was not enough.",
            "Ahh, this will please the gods.",
            "My life now has meaning!"
        )
    ),
    HeroSeed(
        "invoker", "Invoker", "Carl", HeroAttribute.UNIVERSAL,
        listOf(
            "One of my favorites!",
            "I am a beacon of knowledge blazing out across a black sea of ignorance!",
            "Behold the meatball!"
        )
    ),
    HeroSeed(
        "io", "Io", "Wisp", HeroAttribute.UNIVERSAL,
        listOf(
            "*Triumphant Beeps*",
            "*Friendly Beeps*",
            "*Ominous Beeps*"
        )
    ),
    HeroSeed(
        "jakiro", "Jakiro", "Twin Head Dragon", HeroAttribute.INTELLIGENCE,
        listOf(
            "Fire and ice!",
            "We are not amused.",
            "That was cold blooded."
        )
    ),
    HeroSeed(
        "juggernaut", "Juggernaut", "Yurnero", HeroAttribute.AGILITY,
        listOf(
            "There's a fine line between bravery and stupidity.",
            "I'll be back to finish this later.",
            "How many blades am I holding up?"
        )
    ),
    HeroSeed(
        "keeper_of_the_light", "Keeper of the Light", "Ezalor", HeroAttribute.INTELLIGENCE,
        listOf(
            "Do not fear the light—fear me!",
            "Really now, you should have seen that coming.",
            "Get off my lawn…eh, what's a lawn?"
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
            "Never trust a demon.",
            "I will tear you apart!"
        )
    ),
    HeroSeed(
        "leshrac", "Leshrac", "Tormented Soul", HeroAttribute.INTELLIGENCE,
        listOf(
            "A thousand of your kind have fallen before me.",
            "Imbalance demands it!",
            "Ah ha ha! A world out of balance!"
        )
    ),
    HeroSeed(
        "lich", "Lich", "Ethreain", HeroAttribute.INTELLIGENCE,
        listOf(
            "Lich gonna have your mana!",
            "Watch your step, it's six feet down.",
            "Ha ha! Who's ready for a cold one?"
        )
    ),
    HeroSeed(
        "lifestealer", "Lifestealer", "N'aix", HeroAttribute.STRENGTH,
        listOf(
            "You feel the red hand of death.",
            "This pleases the Master.",
            "The master is here!"
        )
    ),
    HeroSeed(
        "lina", "Lina", "Slayer", HeroAttribute.INTELLIGENCE,
        listOf(
            "It's not the heat, it's the humiliation.",
            "That was hot!",
            "Burn baby, burn!"
        )
    ),
    HeroSeed(
        "lion", "Lion", "Demon Witch", HeroAttribute.INTELLIGENCE,
        listOf(
            "Feel the rage of a mage!",
            "Ah, sorry to disappoint you.",
            "I've got the magic touch."
        )
    ),
    HeroSeed(
        "lone_druid", "Lone Druid", "Sylla", HeroAttribute.UNIVERSAL,
        listOf(
            "This burden may be more than I can bear. Heh.",
            "I should know better by now.",
            "Skill comes with age!"
        )
    ),
    HeroSeed(
        "luna", "Luna", "Moon Rider", HeroAttribute.AGILITY,
        listOf(
            "First blood! For Selemene and for the Dark Moon!",
            "Let the sky tear down the unworthy!",
            "Lost in the woods, are you?"
        )
    ),
    HeroSeed(
        "lycan", "Lycan", "Banehallow", HeroAttribute.UNIVERSAL,
        listOf(
            "Wolves need no armor.",
            "Go ahead, just try to kill me!",
            "The wolf is at your door."
        )
    ),
    HeroSeed(
        "magnus", "Magnus", "Magnoceros", HeroAttribute.UNIVERSAL,
        listOf(
            "I tell you what. You touch my horn, I break your face.",
            "Yes, this will do just fine.",
            "Was there ever any doubt?"
        )
    ),
    HeroSeed(
        "marci", "Marci", "Loyal Companion", HeroAttribute.UNIVERSAL,
        listOf(
            "*Greeting Whistle*",
            "*Surprised Whistle*",
            "*Impressed Whistle*"
        )
    ),
    HeroSeed(
        "mars", "Mars", "First Son of Heaven", HeroAttribute.STRENGTH,
        listOf(
            "My thanks will come later, when you least expect it.",
            "THIS IS DOOOOTAAAAA!",
            "Ha ha ha! I'll always remember how foolish you looked..."
        )
    ),
    HeroSeed(
        "medusa", "Medusa", "Gorgon", HeroAttribute.AGILITY,
        listOf(
            "Don't resist the cobra, little bird.",
            "Power is the only beauty.",
            "You knew I was cold-blooded."
        )
    ),
    HeroSeed(
        "meepo", "Meepo", "Geomancer", HeroAttribute.AGILITY,
        listOf(
            "How ya doin?",
            "I guess size ain't everything, eh? Eh!? Ha ha ha aww it is.",
            "I feel fine. Don't know what everyone's worried about."
        )
    ),
    HeroSeed(
        "mirana", "Mirana", "Princess of the Moon", HeroAttribute.UNIVERSAL,
        listOf(
            "It was not luck, but skill!",
            "Run like the dogs you are!",
            "A gift from the night!"
        )
    ),
    HeroSeed(
        "monkey_king", "Monkey King", "Sun Wukong", HeroAttribute.AGILITY,
        listOf(
            "Ohh, I'll be signing autographs out front.",
            "Hey, you're almost as good as me.",
            "This was over before it started."
        )
    )
)
