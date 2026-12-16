#ifndef __ASSEMBLER__
#pragma once
#include <stdlib.h>
#include <string.h>
#include <sys/mount.h>
void prepareApplication(void);

char *browseTelevisions(void);
char *translateString(const char *key, const char *argument);
char *translateCount(const char *key, int count);
void runApplication(void);
char *nextSelection(void);
void finishSelection(void);
int selectTV(const char *names);
char *pairCode(void);
int notice(const char *key, const char *name, const char *action);
void *beginActivity(void);
void endActivity(void *token);
#endif
