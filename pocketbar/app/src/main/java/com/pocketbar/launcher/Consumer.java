package com.pocketbar.launcher;

/** Our own copy of java.util.function.Consumer, which Android only has from 7.0 on. */
public interface Consumer<T> { void accept(T t); }
