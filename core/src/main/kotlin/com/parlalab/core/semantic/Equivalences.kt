package com.parlalab.core.semantic

/**
 * Expresiones que dicen lo mismo en conversaciones de aprendizaje, en forma base.
 * Cada línea es un grupo. WordNet cubre los sinónimos sueltos; esto cubre las
 * frases hechas, que WordNet no relaciona.
 */
internal object Equivalences {
    private const val GROUPS = """
wake up | get up | awake | rise | get out of bed
go to bed | go to sleep | fall asleep | sleep
have breakfast | eat breakfast | breakfast
have lunch | eat lunch | lunch
have dinner | eat dinner | dinner | supper | have supper
get dressed | dress | put on clothes | put on my clothes
take a shower | have a shower | shower
take a bath | have a bath | bathe
brush my teeth | clean my teeth
do homework | do my homework | homework
do exercise | exercise | work out | go to the gym | train
go shopping | shop | do the shopping
watch tv | watch television
listen to music | hear music
surf the internet | go online | browse the internet
get home | arrive home | come home | go home | return home | get back home
at home | in my house | in the house | at my house
take care of | look after | care for
look for | search for | seek
be born in | come from | be from
grow up | be raised
get married | marry
have a good time | have fun | enjoy myself
a lot of | lots of | many | much | plenty of | a lot
a few | some | several | a couple of
a little | a bit | slightly
would like | want | would love | wish
like | enjoy | be fond of | love | be into | be keen on | be interested in | adore
favorite | like best | like most | like the most | prefer | love most | favourite
think | believe | in my opinion | guess | suppose
have to | need to | must | have got to | should
be able to | can | know how to
be good at | do well
work as | be employed as
phone | telephone | mobile | cell phone | cellphone | smartphone
car | automobile
bike | bicycle | cycle
by foot | on foot | walk
bus | coach
underground | subway | metro | tube
plane | airplane | aircraft | fly
taxi | cab
flat | apartment
mom | mother | mum | mommy
dad | father | daddy
brother and sister | sibling
kid | child
husband and wife | couple
movie | film
photo | picture | photograph
job | work | occupation | profession | employment
company | firm | business
shop | store
supermarket | grocery store
doctor | physician
teacher | professor | instructor
soccer | football
holiday | vacation
trip | journey | travel
begin | start | commence
finish | end | complete
big | large | huge
small | little | tiny
beautiful | pretty | lovely | handsome | good looking | gorgeous
smart | intelligent | clever
funny | amusing
nice | kind | friendly | pleasant
tired | exhausted | sleepy
sick | ill | not well | unwell
angry | mad | upset
sad | unhappy
happy | glad | cheerful
tasty | delicious | yummy
great | wonderful | excellent | fantastic | amazing | awesome | very good
bad | terrible | awful | horrible
cheap | inexpensive | not expensive
expensive | costly | not cheap
difficult | hard | tough | not easy
easy | simple | not difficult
quick | fast | rapid
quiet | calm | peaceful
near | close to | next to | not far from | nearby | near to | beside | by
far from | far | far away | a long way
in front of | opposite
buy | purchase | get
speak | talk
tell | say
large city | big city | city | town
soda | soft drink
fries | chips | french fries
hamburger | burger
cook dinner | make dinner | prepare dinner | cook | prepare
mathematics | math | maths
afraid | scared | frightened
cookie | biscuit
candy | sweet
rainy | raining | rain
sunny | sun
early | early in the morning
every day | daily | each day
every week | weekly | once a week
twice | two times | 2 times
once | one time | 1 time
at the weekend | on weekends | on the weekend | on saturday and sunday | weekend
at the moment | now | right now | currently
in the future | someday | one day
nobody | no one
own | have | possess | have got | there is | there are
because of | because | due to
study | learn | student
visit | go to see | come to see
help | assist | give a hand
stay | remain
live | reside
relax | rest | take a rest | chill
meet | get together with | hang out with
check | bill
party of | people in my party | group of
of course | certainly | sure
thank you | thanks
"""

    /** Verbos que suelen intercambiarse sin cambiar el dato: "I have / eat / drink coffee", "I go / travel / take the bus". */
    private const val LOOSE = """
have | eat | drink | get | take | consume | order
go | travel | take | use | ride | drive | come | get | commute | catch
do | make | play | practice | practise
have | keep | own
be | feel | look | seem
"""

    private fun parse(text: String): List<List<List<String>>> =
        text.trim().lines().map { line -> line.split('|').map { it.trim().split(' ') } }

    val groups: List<List<List<String>>> = parse(GROUPS)
    val loose: List<Set<String>> = parse(LOOSE).map { g -> g.map { it.single() }.toSet() }

    /** Contrarios que cambian el sentido aunque el resto de la frase sea igual. */
    val opposites: Map<String, Set<String>> = buildMap<String, MutableSet<String>> {
        val pairs = "before after;left right;up down;inside outside;in out;near far;open close;open closed;start finish;arrive leave;buy sell;hot cold;warm cold;big small;tall short;long short;" +
            "young old;new old;rich poor;happy sad;easy difficult;cheap expensive;fast slow;early late;morning evening;morning night;morning afternoon;afternoon night;day night;always never;" +
            "usually rarely;always rarely;often rarely;usually never;often never;first last;more less;north south;east west;yesterday tomorrow;yesterday today;today tomorrow;" +
            "summer winter;boy girl;man woman;brother sister;mother father;son daughter;husband wife;single married;good bad;clean dirty;full empty;heavy light;black white;win lose;" +
            "remember forget;alone together;upstairs downstairs;with without;everybody nobody;everything nothing"
        for (pair in pairs.split(';')) {
            val (a, b) = pair.split(' ')
            getOrPut(a) { mutableSetOf() } += b
            getOrPut(b) { mutableSetOf() } += a
        }
    }
}
