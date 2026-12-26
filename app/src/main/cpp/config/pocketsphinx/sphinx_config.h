/* Configuración de PocketSphinx para Android (32 y 64 bits). La original la genera su CMake. */
#ifndef PARLA_SPHINX_CONFIG_H
#define PARLA_SPHINX_CONFIG_H
#define DEFAULT_RADIX 12
#ifndef HAVE_STDINT_H
#define HAVE_STDINT_H
#endif
#ifndef HAVE_LONG_LONG
#define HAVE_LONG_LONG
#endif
#ifdef __LP64__
#define SIZEOF_LONG 8
#else
#define SIZEOF_LONG 4
#endif
#define SIZEOF_LONG_LONG 8
#endif
