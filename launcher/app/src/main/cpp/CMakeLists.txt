# AirPlay's FairPlay key unwrapping (playfair, from RPiPlay/UxPlay, GPL-3.0: see playfair/LICENSE.md).
# Everything else of the AirPlay receiver is Java (com.gathin.tvhome.airplay).
cmake_minimum_required(VERSION 3.18)
project(airplayfp C)
add_library(airplayfp SHARED
        fp_jni.c
        playfair/playfair.c
        playfair/omg_hax.c
        playfair/hand_garble.c
        playfair/modified_md5.c
        playfair/sap_hash.c)
target_compile_options(airplayfp PRIVATE -O2 -w -fvisibility=hidden)
target_link_options(airplayfp PRIVATE -Wl,--gc-sections -s)
