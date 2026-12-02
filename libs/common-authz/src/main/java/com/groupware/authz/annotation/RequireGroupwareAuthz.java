package com.groupware.authz.annotation;

import java.lang.annotation.*;

@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface RequireGroupwareAuthz {
    String resource();
    String action();
}
