package dev.rift.archive

fun main() {
    check(SearchTiming.debounce(false)==40L)
    check(SearchTiming.debounce(true)==65L)
    for (scanned in listOf(0,9999,10000,150000)) {
        check(SearchTiming.poll(true,scanned,false) in 55L..100L)
        check(SearchTiming.poll(false,scanned,false)==180L)
        check(SearchTiming.poll(true,scanned,true)==180L)
        check(SearchTiming.poll(false,scanned,true)==360L)
    }
    println("Search timing: 18 policy assertions passed")
}
