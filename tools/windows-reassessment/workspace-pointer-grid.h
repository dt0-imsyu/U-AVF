#ifndef UAVF_WINDOW_POINTER_GRID_H
#define UAVF_WINDOW_POINTER_GRID_H

typedef struct { int x,y; } UavfMousePoint;

/* One fixed target scanout has physical dimensions W×H; the desktop dimensions
 * are swapped for an odd orientation. Undo the .136 DDI's target rotation. */
static inline int uavf_scanout_to_desktop(int dw,int dh,unsigned r,int x,int y,UavfMousePoint *out) {
    if(!out || dw<2 || dh<2 || dw>4096 || dh>4096 || r>3 ||
       x<0 || y<0 || x>=((r&1)?dh:dw) || y>=((r&1)?dw:dh))
        return 0;
    switch(r){
    case 1:out->x=dw-1-y; out->y=x;break;
    case 2:out->x=dw-1-x; out->y=dh-1-y;break;
    case 3:out->x=y; out->y=dh-1-x;break;
    default:out->x=x;out->y=y;break;
    }
    return 1;
}

#endif
